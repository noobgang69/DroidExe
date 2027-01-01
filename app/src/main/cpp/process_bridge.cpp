#include "droidexe_native.h"

#include <android/log.h>
#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define TAG "DroidExeProc"

extern "C" int droidexe_chmod_recursive_exec(const char* path) {
    if (!path) return -EINVAL;
    struct stat st{};
    if (lstat(path, &st) != 0) return -errno;
    mode_t mode = st.st_mode | S_IXUSR | S_IRUSR | S_IWUSR | S_IXGRP | S_IRGRP | S_IXOTH | S_IROTH;
    return (chmod(path, mode) == 0) ? 0 : -errno;
}

extern "C" int droidexe_create_symlink(const char* target, const char* link_path) {
    if (!target || !link_path) return -EINVAL;
    struct stat st{};
    if (lstat(link_path, &st) == 0) {
        if (S_ISLNK(st.st_mode)) {
            unlink(link_path);
        } else {
            return EEXIST; // Do not clobber real files/directories
        }
    }
    if (symlink(target, link_path) != 0) {
        __android_log_print(ANDROID_LOG_WARN, TAG,
                            "symlink(%s -> %s) failed: %s",
                            link_path, target, strerror(errno));
        return -errno;
    }
    return 0;
}

extern "C" int droidexe_kill_process_group(pid_t pgid, int grace_ms) {
    if (pgid <= 1) return -EINVAL;
    if (kill(-pgid, SIGTERM) != 0 && errno != ESRCH) {
        return -errno;
    }
    int waited = 0;
    const int step_ms = 50;
    while (waited < grace_ms) {
        if (kill(-pgid, 0) != 0 && errno == ESRCH) {
            return 0;
        }
        usleep(step_ms * 1000);
        waited += step_ms;
    }
    kill(-pgid, SIGKILL);
    int status = 0;
    while (waitpid(-pgid, &status, WNOHANG) > 0) {}
    __android_log_print(ANDROID_LOG_INFO, TAG, "Force-killed pgid=%d after %dms", pgid, grace_ms);
    return 0;
}
