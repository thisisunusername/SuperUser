#include <unistd.h>
#include <spawn.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <sys/prctl.h>
#include <signal.h>
#include <errno.h>

#define SU_PATH "/dev/socket/suu"

#define LSETATTR_SUCCESS 0
#define LSETATTR_ERROR_NOTDIR -1
#define LSETATTR_ERROR_STAT -2

static int access_allowlist(const char *app_name, const char *command) {
    const char *allowlist_file = "/data/adb/superuser_allowlist.txt";
    FILE *fp = fopen(allowlist_file, "r");
    if (!fp) return 0;  # 默认拒绝
    
    char line[256];
    while (fgets(line, sizeof(line), fp)) {
        char app[128], comm[128];
        if (sscanf(line, "%127s %127s", app, comm) == 2) {
            if (strcmp(app, app_name) == 0 && strcmp(comm, command) == 0) {
                fclose(fp);
                return 1;  # 允许
            }
        }
    }
    fclose(fp);
    return 0;
}

static int check_blacklist(const char *app_name, const char *command) {
    const char *blacklist_file = "/data/adb/superuser_blacklist.txt";
    FILE *fp = fopen(blacklist_file, "r");
    if (!fp) return 0;  # 默认允许
    
    char line[256];
    while (fgets(line, sizeof(line), fp)) {
        char app[128], comm[128];
        if (sscanf(line, "%127s %127s", app, comm) == 2) {
            if (strcmp(app, app_name) == 0 && strcmp(comm, command) == 0) {
                fclose(fp);
                return 1;  # 黑名单拒绝
            }
        }
    }
    fclose(fp);
    return 0;
}

static int check_allowlist_exec(const char *exec_path) {
    const char *allowlist_file = "/data/adb/superuser_allowlist.txt";
    FILE *fp = fopen(allowlist_file, "r");
    if (!fp) return 0;
    
    char line[256];
    while (fgets(line, sizeof(line), fp)) {
        if (strncmp(line, "/system/xbin/", 13) == 0 ||
            strncmp(line, "/system/bin/", 12) == 0 ||
            strncmp(line, "/sbin/", 6) == 0) {
            if (strcmp(line, exec_path) == 0) {
                fclose(fp);
                return 1;
            }
        }
    }
    fclose(fp);
    return 0;
}

void daemonize() {
    int fd0 = open("/dev/null", O_RDWR);
    int fd1 = dup(0);
    int fd2 = dup(0);
    
    setsid();
    
    pid_t pid = fork();
    if (pid > 0) {
        exit(0);
    } else if (pid < 0) {
        perror("fork failed");
        exit(1);
    }
    
    chdir("/");
    
    umask(0);
    
    // 重定向标准文件描述符
    dup2(0, 0);
    dup2(1, 1);
    dup2(2, 2);
}

struct sockaddr_un create_sockaddr(const char *path) {
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
    return addr;
}

int main(int argc, char *argv[]) {
    // Don't daemonize for init process
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--daemonize") == 0) {
            daemonize();
            break;
        }
    }
    
    // Create socket directory
    mkdir("/dev/socket", 0755);
    
    // Server socket
    int server_fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (server_fd < 0) {
        perror("socket creation failed");
        return 1;
    }
    
    struct sockaddr_un addr = create_sockaddr(SU_PATH);
    
    // Remove existing socket
    unlink(SU_PATH);
    
    if (bind(server_fd, (struct sockaddr*)&addr, sizeof(addr)) < 0) {
        perror("bind failed");
        close(server_fd);
        return 1;
    }
    
    if (listen(server_fd, 10) < 0) {
        perror("listen failed");
        close(server_fd);
        unlink(SU_PATH);
        return 1;
    }
    
    puts("SuperUser SU daemon started");
    
    while (1) {
        int client_fd = accept(server_fd, NULL, NULL);
        if (client_fd < 0) {
            perror("accept failed");
            continue;
        }
        
        printf("Client connected\n");
        
        char buffer[1024];
        ssize_t n = read(client_fd, buffer, sizeof(buffer) - 1);
        if (n <= 0) {
            close(client_fd);
            continue;
        }
        buffer[n] = '\0';
        
        printf("Received: %s\n", buffer);
        
        char app_name[128] = "unknown";
        char command[128] = "";
        char *saveptr = NULL;
        
        char *token = strtok_r(buffer, " ", &saveptr);
        if (token) strcpy(app_name, token);
        
        token = strtok_r(NULL, " ", &saveptr);
        if (token) strcpy(command, token);
        
        // Check AllowList
        if (!check_allowlist_exec(command)) {
            printf("Command %s not in allowlist, rejecting\n", command);
            const char *reject_msg = "Root Access Denied\n";
            write(client_fd, reject_msg, strlen(reject_msg));
            close(client_fd);
            continue;
        }
        
        // Execute command
        pid_t pid;
        int status;
        
        // Drop privilege but keep effective UID 0
        setresuid(geteuid(), geteuid(), geteuid());
        
        char *new_argv[2];
        new_argv[0] = command;
        new_argv[1] = NULL;
        
        execvp(command, new_argv);
        
        // If execvp fails
        const char *error_msg = "Failed to execute command\n";
        write(client_fd, error_msg, strlen(error_msg));
        
        close(client_fd);
    }
    
    return 0;
}