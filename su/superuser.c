// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: GPL-2.0
/*
 * superuser.c - SuperUser kernel module
 *
 * Design (intentionally different from KernelSU):
 *   - Only one path is hooked: execve() of /system/bin/su. Every other
 *     binary and syscall keeps the stock behaviour.
 *   - No magic syscall number, no prctl()/ioctl() backdoor interface.
 *   - The daemon is started by the patched ramdisk rc, which also insmods
 *     this module; module presence is the "rooted" ground truth.
 *
 * Flow:
 *   init   -> insmod /lib/modules/superuser.ko      (rc injected by the app)
 *   init   -> start suu_daemon (/system/bin/suu)
 *   kernel -> intercept only execve("/system/bin/su"), elevate when the
 *             calling uid is present in /data/adb/superuser_allowlist.txt
 */

#include <linux/module.h>
#include <linux/kernel.h>
#include <linux/init.h>
#include <linux/sched.h>
#include <linux/cred.h>
#include <linux/fs.h>
#include <linux/binfmts.h>
#include <linux/kprobes.h>
#include <linux/version.h>
#include <linux/uaccess.h>
#include <linux/slab.h>
#include <linux/string.h>
#include <linux/uidgid.h>

#define SU_PATH "/system/bin/su"
#define ALLOWLIST_PATH "/data/adb/superuser_allowlist.txt"

/*
 * filp_open()/kernel_read() live in the VFS internal namespace on 5.10/5.15
 * GKI kernels. Without this import modpost rejects the module with
 *   "uses symbol ... from namespace VFS_internal_... but does not import it".
 *
 * Kernels >= 6.13 changed MODULE_IMPORT_NS() to require a string literal
 * (it used to stringify the token itself), so the invocation differs per
 * version. Older trees without namespaces simply skip this block.
 */
#if defined(MODULE_IMPORT_NS)
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 13, 0)
MODULE_IMPORT_NS("VFS_internal_I_am_really_a_filesystem_and_am_NOT_a_driver");
#else
MODULE_IMPORT_NS(VFS_internal_I_am_really_a_filesystem_and_am_NOT_a_driver);
#endif
#endif

static struct kprobe kp_su;

/*
 * Allowlist lookup. Format, one per line:
 *     <package>|<uid>|<granted>
 * Missing/unreadable file means "deny" so the module fails closed.
 */
static bool superuser_uid_allowed(kuid_t uid)
{
	struct file *f;
	loff_t pos = 0;
	char *buf;
	ssize_t n;
	char *line, *next;
	bool allowed = false;

	f = filp_open(ALLOWLIST_PATH, O_RDONLY, 0);
	if (IS_ERR(f))
		return false;

	buf = kzalloc(PAGE_SIZE, GFP_KERNEL);
	if (!buf) {
		filp_close(f, NULL);
		return false;
	}

	n = kernel_read(f, buf, PAGE_SIZE - 1, &pos);
	filp_close(f, NULL);
	if (n <= 0) {
		kfree(buf);
		return false;
	}
	buf[n] = '\0';

	for (line = buf; line && *line; line = next) {
		char *sep1, *sep2;
		unsigned long entry_uid;
		int granted;

		next = strchr(line, '\n');
		if (next)
			*next++ = '\0';

		if (*line == '#' || *line == '\0')
			continue;

		sep1 = strchr(line, '|');
		if (!sep1)
			continue;
		*sep1 = '\0';
		sep2 = strchr(sep1 + 1, '|');
		if (!sep2)
			continue;
		*sep2 = '\0';

		if (kstrtoul(sep1 + 1, 10, &entry_uid) != 0)
			continue;
		if (kstrtoint(sep2 + 1, 10, &granted) != 0)
			continue;

		if (entry_uid == __kuid_val(uid) && granted == 1) {
			allowed = true;
			break;
		}
	}

	kfree(buf);
	return allowed;
}

/* True when the execve() target is exactly /system/bin/su. */
static bool is_su_exec(const char __user *filename)
{
	char buf[64];

	if (!filename)
		return false;
	if (strncpy_from_user(buf, filename, sizeof(buf) - 1) < 0)
		return false;
	buf[sizeof(buf) - 1] = '\0';
	return strcmp(buf, SU_PATH) == 0;
}

/*
 * execve pre-handler. Only the su binary is affected; the decision whether to
 * elevate is delegated to the allowlist managed by the SuperUser app.
 */
static int pre_execve(struct kprobe *p, struct pt_regs *regs)
{
	const char __user *filename;
	kuid_t uid;

#if defined(CONFIG_ARM64)
	filename = (const char __user *)regs->regs[0];
#elif defined(CONFIG_ARM)
	filename = (const char __user *)regs->ARM_r0;
#elif defined(CONFIG_X86_64)
	filename = (const char __user *)regs->di;
#else
	return 0;
#endif

	if (!is_su_exec(filename))
		return 0;

	uid = current_uid();
	if (!superuser_uid_allowed(uid)) {
		pr_info("superuser: denied uid %u\n", __kuid_val(uid));
		return 0;
	}

	{
		struct cred *new = prepare_creds();

		if (new) {
			new->euid = GLOBAL_ROOT_UID;
			new->egid = GLOBAL_ROOT_GID;
			commit_creds(new);
			pr_info("superuser: elevated uid %u\n", __kuid_val(uid));
		}
	}

	return 0;
}

static int __init superuser_init(void)
{
	int ret;

	kp_su.symbol_name = "do_execveat_common";
	kp_su.pre_handler = pre_execve;

	ret = register_kprobe(&kp_su);
	if (ret) {
		/* older kernels */
		kp_su.symbol_name = "__do_execve_file";
		ret = register_kprobe(&kp_su);
	}
	if (ret) {
		pr_err("superuser: cannot hook execve (%d)\n", ret);
		return ret;
	}

	pr_info("superuser: loaded, hooking %s only\n", SU_PATH);
	return 0;
}

static void __exit superuser_exit(void)
{
	unregister_kprobe(&kp_su);
	pr_info("superuser: unloaded\n");
}

module_init(superuser_init);
module_exit(superuser_exit);

MODULE_LICENSE("GPL");
MODULE_AUTHOR("SuperUser");
MODULE_DESCRIPTION("SuperUser: elevates only /system/bin/su");
MODULE_VERSION("1.0");