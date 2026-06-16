// mesin.c -- Native PTY layer for Mesin Android terminal emulator.
//
// Exposes four JNI entry points used from Kotlin:
//   createSubprocess  - opens /dev/ptmx, forks, execs the shell in the child,
//                       returns the master fd and records the child PID.
//   setPtyWindowSize  - ioctl(TIOCSWINSZ) so the shell learns about resizes.
//   waitFor           - blocks in waitpid() until the shell exits.
//   close             - closes the master fd.

#include <jni.h>
#include <android/log.h>

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <pty.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#define LOG_TAG "mesin-native"
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define JNI_VISIBLE __attribute__((visibility("default")))

static int throw_runtime_exception(JNIEnv *env, const char *msg) {
    jclass ex_class = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (ex_class != NULL) {
        (*env)->ThrowNew(env, ex_class, msg);
    }
    return -1;
}

static int create_subprocess_impl(JNIEnv *env,
                                  const char *cmd, const char *cwd,
                                  char *const argv[], char *const envp[],
                                  int *out_pid,
                                  int rows, int cols,
                                  int cell_width, int cell_height) {
    int ptm = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (ptm < 0) {
        ALOGE("cannot open /dev/ptmx: %s", strerror(errno));
        return throw_runtime_exception(env, "Cannot open /dev/ptmx");
    }

    char slave_path[64];
    if (grantpt(ptm) != 0 || unlockpt(ptm) != 0 ||
        ptsname_r(ptm, slave_path, sizeof(slave_path)) != 0) {
        ALOGE("pty setup failed: %s", strerror(errno));
        close(ptm);
        return throw_runtime_exception(env, "PTY setup failed");
    }

    struct winsize sz;
    memset(&sz, 0, sizeof(sz));
    sz.ws_row = (unsigned short)rows;
    sz.ws_col = (unsigned short)cols;
    sz.ws_xpixel = (unsigned short)(cols * cell_width);
    sz.ws_ypixel = (unsigned short)(rows * cell_height);
    if (ioctl(ptm, TIOCSWINSZ, &sz) < 0) {
        ALOGE("ioctl TIOCSWINSZ failed: %s", strerror(errno));
    }

    pid_t pid = fork();
    if (pid < 0) {
        ALOGE("fork failed: %s", strerror(errno));
        close(ptm);
        return throw_runtime_exception(env, "fork() failed");
    }

    if (pid == 0) {
        // ===== Child process =====
        // Become session leader so the slave pty can become our controlling tty.
        setsid();

        int pts = open(slave_path, O_RDWR);
        if (pts < 0) {
            fprintf(stderr, "mesin: cannot open slave pty: %s\n", strerror(errno));
            _exit(127);
        }

        // Acquire the controlling terminal.
        ioctl(pts, TIOCSCTTY, 0);

        dup2(pts, STDIN_FILENO);
        dup2(pts, STDOUT_FILENO);
        dup2(pts, STDERR_FILENO);

        // Close every inherited fd > 2 so the shell starts clean.
        DIR *fd_dir = opendir("/proc/self/fd");
        if (fd_dir != NULL) {
            int dir_fd = dirfd(fd_dir);
            struct dirent *ent;
            while ((ent = readdir(fd_dir)) != NULL) {
                int fd = atoi(ent->d_name);
                if (fd > STDERR_FILENO && fd != dir_fd) {
                    close(fd);
                }
            }
            closedir(fd_dir);
        }

        // Android's zygote blocks several signals; unblock everything so the
        // shell and its children behave like on a normal Linux system.
        sigset_t all_signals;
        sigfillset(&all_signals);
        sigprocmask(SIG_UNBLOCK, &all_signals, NULL);

        // Reset SIGPIPE to default (zygote sets it to SIG_IGN).
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);

        // Install a fresh environment from the caller.
        clearenv();
        for (int i = 0; envp[i] != NULL; i++) {
            putenv(envp[i]);
        }

        if (cwd != NULL && cwd[0] != '\0') {
            if (chdir(cwd) != 0) {
                // Non-fatal: fall back to whatever $HOME resolves to.
                chdir("/");
            }
        }

        execvp(cmd, argv);
        fprintf(stderr, "mesin: exec(%s) failed: %s\n", cmd, strerror(errno));
        _exit(127);
    }

    // ===== Parent process =====
    *out_pid = (int)pid;
    return ptm;
}

JNI_VISIBLE
JNIEXPORT jint JNICALL
Java_dev_jondri_mesin_terminal_JNI_createSubprocess(
        JNIEnv *env, jclass clazz,
        jstring j_cmd, jstring j_cwd,
        jobjectArray j_args, jobjectArray j_env,
        jintArray j_pid_out,
        jint rows, jint cols,
        jint cell_width, jint cell_height) {
    (void)clazz;

    const char *cmd = (*env)->GetStringUTFChars(env, j_cmd, NULL);
    const char *cwd = j_cwd != NULL
            ? (*env)->GetStringUTFChars(env, j_cwd, NULL)
            : NULL;

    jsize argc = j_args != NULL ? (*env)->GetArrayLength(env, j_args) : 0;
    char **argv = (char **)calloc((size_t)argc + 2, sizeof(char *));
    argv[0] = strdup(cmd);
    for (jsize i = 0; i < argc; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, j_args, i);
        const char *cs = (*env)->GetStringUTFChars(env, s, NULL);
        argv[i + 1] = strdup(cs);
        (*env)->ReleaseStringUTFChars(env, s, cs);
        (*env)->DeleteLocalRef(env, s);
    }
    argv[argc + 1] = NULL;

    jsize envc = j_env != NULL ? (*env)->GetArrayLength(env, j_env) : 0;
    char **envp = (char **)calloc((size_t)envc + 1, sizeof(char *));
    for (jsize i = 0; i < envc; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, j_env, i);
        const char *cs = (*env)->GetStringUTFChars(env, s, NULL);
        envp[i] = strdup(cs);
        (*env)->ReleaseStringUTFChars(env, s, cs);
        (*env)->DeleteLocalRef(env, s);
    }
    envp[envc] = NULL;

    int child_pid = -1;
    int master_fd = create_subprocess_impl(
            env, cmd, cwd, argv, envp, &child_pid,
            rows, cols, cell_width, cell_height);

    (*env)->ReleaseStringUTFChars(env, j_cmd, cmd);
    if (cwd != NULL) {
        (*env)->ReleaseStringUTFChars(env, j_cwd, cwd);
    }

    for (jsize i = 0; argv[i] != NULL; i++) free(argv[i]);
    free(argv);
    for (jsize i = 0; envp[i] != NULL; i++) free(envp[i]);
    free(envp);

    if (child_pid >= 0 && j_pid_out != NULL) {
        jint pid_out = (jint)child_pid;
        (*env)->SetIntArrayRegion(env, j_pid_out, 0, 1, &pid_out);
    }

    return (jint)master_fd;
}

JNI_VISIBLE
JNIEXPORT void JNICALL
Java_dev_jondri_mesin_terminal_JNI_setPtyWindowSize(
        JNIEnv *env, jclass clazz, jint fd,
        jint rows, jint cols, jint cell_width, jint cell_height) {
    (void)env; (void)clazz;
    struct winsize sz;
    memset(&sz, 0, sizeof(sz));
    sz.ws_row = (unsigned short)rows;
    sz.ws_col = (unsigned short)cols;
    sz.ws_xpixel = (unsigned short)(cols * cell_width);
    sz.ws_ypixel = (unsigned short)(rows * cell_height);
    ioctl(fd, TIOCSWINSZ, &sz);
}

JNI_VISIBLE
JNIEXPORT jint JNICALL
Java_dev_jondri_mesin_terminal_JNI_waitFor(JNIEnv *env, jclass clazz, jint pid) {
    (void)env; (void)clazz;
    int status = 0;
    while (waitpid((pid_t)pid, &status, 0) == -1) {
        if (errno != EINTR) return 1;
    }
    if (WIFEXITED(status)) return (jint)WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return (jint)(-WTERMSIG(status));
    return 1;
}

JNI_VISIBLE
JNIEXPORT void JNICALL
Java_dev_jondri_mesin_terminal_JNI_close(JNIEnv *env, jclass clazz, jint fd) {
    (void)env; (void)clazz;
    close(fd);
}
