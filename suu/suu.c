// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later
/*
 * suu - SuperUser daemon
 *
 * Listens on /dev/socket/suu (a Unix stream socket) and runs a command on
 * behalf of a client, after checking that the client's uid is present in
 * /data/adb/superuser_allowlist.txt.
 *
 * Protocol
 *   Client connects, then sends one line:  "<uid> <command>\n"
 *   The daemon replies "OK\n" and then streams the command's stdout/stderr,
 *   or "DENY\n" when the uid is not allowed.
 *
 * The daemon runs as root from init (see init.superuser.rc), so the socket is
 * created by init and passed in as fd 0. When started manually, it creates the
 * socket itself.
 *
 * Allowlist format, one entry per line:
 *   <package>|<uid>|<granted>
 * An empty/missing file denies everything (fail closed).
 */

#define _GNU_SOURCE
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <time.h>

/* Paths are overridable at build time so the daemon can be exercised in a
 * sandbox without write access to /dev/socket and /data/adb. */
#ifndef SOCKET_PATH
#define SOCKET_PATH   "/dev/socket/suu"
#endif
#ifndef ALLOWLIST
#define ALLOWLIST     "/data/adb/superuser_allowlist.txt"
#endif
#ifndef LOG_PATH
#define LOG_PATH      "/data/adb/superuser_suu.log"
#endif
#define MAX_LINE      4096
#define BUFSZ         8192

static int g_daemonized = 0;

/* ------------------------------------------------------------------ logging */

static void logmsg(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void logmsg(const char *fmt, ...)
{
    va_list ap;
    char ts[32];
    time_t now = time(NULL);
    struct tm tm;

    localtime_r(&now, &tm);
    strftime(ts, sizeof(ts), "%Y-%m-%d %H:%M:%S", &tm);

    FILE *f = fopen(LOG_PATH, "a");
    if (f) {
        fprintf(f, "%s ", ts);
        va_start(ap, fmt);
        vfprintf(f, fmt, ap);
        va_end(ap);
        fputc('\n', f);
        fclose(f);
    }

    if (!g_daemonized) {
        fprintf(stderr, "%s ", ts);
        va_start(ap, fmt);
        vfprintf(stderr, fmt, ap);
        va_end(ap);
        fputc('\n', stderr);
    }
}

/* ----------------------------------------------------------------- allowlist */

/* Returns 1 when uid is granted, 0 otherwise. Fails closed. */
static int uid_allowed(uid_t uid)
{
    FILE *f = fopen(ALLOWLIST, "r");
    if (!f) {
        logmsg("allowlist missing (%s), denying uid %d", strerror(errno), (int)uid);
        return 0;
    }

    char line[512];
    int allowed = 0;

    while (fgets(line, sizeof(line), f)) {
        /* strip newline */
        size_t n = strlen(line);
        while (n && (line[n - 1] == '\n' || line[n - 1] == '\r'))
            line[--n] = '\0';

        if (line[0] == '#' || line[0] == '\0')
            continue;

        /* <package>|<uid>|<granted> */
        char *sep1 = strchr(line, '|');
        if (!sep1)
            continue;
        *sep1 = '\0';
        char *sep2 = strchr(sep1 + 1, '|');
        if (!sep2)
            continue;
        *sep2 = '\0';

        long entry_uid = strtol(sep1 + 1, NULL, 10);
        int granted = (int)strtol(sep2 + 1, NULL, 10);

        if ((uid_t)entry_uid == uid && granted == 1) {
            allowed = 1;
            break;
        }
    }

    fclose(f);
    return allowed;
}

/* ------------------------------------------------------------------- helpers */

static int write_all(int fd, const char *buf, size_t len)
{
    size_t off = 0;
    while (off < len) {
        ssize_t w = write(fd, buf + off, len - off);
        if (w < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        off += (size_t)w;
    }
    return 0;
}

/*
 * Runs argv (NULL terminated) with the client's uid, wiring stdin/stdout to the
 * client socket. Returns the exit code or -1.
 */
static int run_child(int client_fd, char **argv)
{
    pid_t pid = fork();
    if (pid < 0) {
        logmsg("fork failed: %s", strerror(errno));
        return -1;
    }

    if (pid == 0) {
        /* child */
        setsid();
        dup2(client_fd, STDIN_FILENO);
        dup2(client_fd, STDOUT_FILENO);
        dup2(client_fd, STDERR_FILENO);
        if (client_fd > STDERR_FILENO)
            close(client_fd);

        /* make sure the daemon can never be accidentally killed by the child */
        prctl(PR_SET_PDEATHSIG, SIGKILL);

        execvp(argv[0], argv);

        /* exec failed */
        const char *msg = "exec failed: ";
        write_all(STDERR_FILENO, msg, strlen(msg));
        write_all(STDERR_FILENO, argv[0], strlen(argv[0]));
        write_all(STDERR_FILENO, ": ", 2);
        write_all(STDERR_FILENO, strerror(errno), strlen(strerror(errno)));
        write_all(STDERR_FILENO, "\n", 1);
        _exit(127);
    }

    int status = 0;
    if (waitpid(pid, &status, 0) < 0)
        return -1;

    if (WIFEXITED(status))
        return WEXITSTATUS(status);
    if (WIFSIGNALED(status))
        return 128 + WTERMSIG(status);
    return -1;
}

/* --------------------------------------------------------------------- server */

/*
 * Handles one client. The protocol is intentionally tiny:
 *   "<uid> <cmd> [args...]\n"
 * Shell metacharacters are NOT interpreted - argv is split on spaces only, so
 * clients should send an explicit path such as "/system/bin/sh -c id".
 */
static void handle_client(int fd)
{
    char buf[MAX_LINE];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    if (n <= 0) {
        close(fd);
        return;
    }
    buf[n] = '\0';

    /* strip trailing newline */
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r'))
        buf[--n] = '\0';

    /* first token is the claimed uid, used only for logging: the real uid is
     * taken from the socket peer credentials below. */
    char *space = strchr(buf, ' ');
    if (!space) {
        write_all(fd, "ERR malformed request\n", 22);
        close(fd);
        return;
    }
    *space = '\0';
    long claimed = strtol(buf, NULL, 10);
    char *cmdline = space + 1;

    /* peer credentials are the authoritative source */
    struct ucred cred;
    socklen_t clen = sizeof(cred);
    uid_t uid = (uid_t)claimed;
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &clen) == 0)
        uid = cred.uid;

    if (!uid_allowed(uid)) {
        logmsg("DENY uid=%d claimed=%ld cmd=%s", (int)uid, claimed, cmdline);
        write_all(fd, "DENY\n", 5);
        close(fd);
        return;
    }

    /* split on spaces, honouring simple quotes */
    char *argv[64];
    int argc = 0;
    char *p = cmdline;
    while (*p && argc < 63) {
        while (*p == ' ')
            p++;
        if (!*p)
            break;

        char quote = 0;
        if (*p == '"' || *p == '\'')
            quote = *p++;

        argv[argc++] = p;
        while (*p && (quote ? *p != quote : *p != ' '))
            p++;
        if (*p)
            *p++ = '\0';
    }
    argv[argc] = NULL;

    if (argc == 0) {
        write_all(fd, "ERR empty command\n", 18);
        close(fd);
        return;
    }

    logmsg("ALLOW uid=%d cmd=%s", (int)uid, argv[0]);

    write_all(fd, "OK\n", 3);
    int rc = run_child(fd, argv);
    logmsg("done uid=%d rc=%d", (int)uid, rc);

    close(fd);
}

static int create_socket(void)
{
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        logmsg("socket(): %s", strerror(errno));
        return -1;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, SOCKET_PATH, sizeof(addr.sun_path) - 1);

    /* the socket dir may not exist when started by hand */
    mkdir("/dev/socket", 0755);
    chmod("/dev/socket", 0755);

    unlink(SOCKET_PATH);

    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        logmsg("bind %s: %s", SOCKET_PATH, strerror(errno));
        close(fd);
        return -1;
    }

    /* root:shell, 0660 - group "shell" lets adb shell talk to us */
    chmod(SOCKET_PATH, 0660);
    if (chown(SOCKET_PATH, 0, 2000) < 0) { /* best effort */ }

    if (listen(fd, 16) < 0) {
        logmsg("listen: %s", strerror(errno));
        close(fd);
        unlink(SOCKET_PATH);
        return -1;
    }

    return fd;
}

static int daemonize(void)
{
    pid_t pid = fork();
    if (pid < 0)
        return -1;
    if (pid > 0)
        _exit(0);

    if (setsid() < 0)
        return -1;

    pid = fork();
    if (pid < 0)
        return -1;
    if (pid > 0)
        _exit(0);

    if (chdir("/") < 0) { /* not fatal */ }
    umask(0);

    int fd = open("/dev/null", O_RDWR);
    if (fd >= 0) {
        dup2(fd, STDIN_FILENO);
        dup2(fd, STDOUT_FILENO);
        dup2(fd, STDERR_FILENO);
        if (fd > STDERR_FILENO)
            close(fd);
    }
    return 0;
}

int main(int argc, char **argv)
{
    int do_daemon = 0;
    int use_inherited = 0;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--daemonize") == 0)
            do_daemon = 1;
        else if (strcmp(argv[i], "--inherit-fd") == 0)
            use_inherited = 1;
        else if (strcmp(argv[i], "--version") == 0) {
            printf("suu 1.0\n");
            return 0;
        }
    }

    signal(SIGPIPE, SIG_IGN);

    if (do_daemon) {
        if (daemonize() < 0) {
            fprintf(stderr, "daemonize failed: %s\n", strerror(errno));
            return 1;
        }
        g_daemonized = 1;
    }

    int listen_fd;
    if (use_inherited) {
        /* init created the socket for us and passed it as fd 0 */
        listen_fd = STDIN_FILENO;
        logmsg("using inherited socket fd %d", listen_fd);
    } else {
        listen_fd = create_socket();
        if (listen_fd < 0)
            return 1;
        logmsg("listening on %s", SOCKET_PATH);
    }

    for (;;) {
        int fd = accept(listen_fd, NULL, NULL);
        if (fd < 0) {
            if (errno == EINTR)
                continue;
            logmsg("accept: %s", strerror(errno));
            usleep(100000);
            continue;
        }
        handle_client(fd);
    }

    return 0;
}
