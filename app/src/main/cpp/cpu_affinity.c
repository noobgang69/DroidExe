#define _GNU_SOURCE
#include "droidexe_native.h"

#include <android/log.h>
#include <dirent.h>
#include <errno.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define TAG "DroidExeAffinity"

static int apply_mask_to_tid(pid_t tid, uint64_t cpu_mask) {
    cpu_set_t cpuset;
    CPU_ZERO(&cpuset);
    int set_count = 0;
    for (int cpu = 0; cpu < 64 && cpu < CPU_SETSIZE; ++cpu) {
        if ((cpu_mask >> cpu) & 1ULL) {
            CPU_SET(cpu, &cpuset);
            set_count++;
        }
    }
    if (set_count == 0) {
        return -EINVAL;
    }
    if (sched_setaffinity(tid, sizeof(cpu_set_t), &cpuset) != 0) {
        return -errno;
    }
    return 0;
}

int droidexe_set_self_affinity(uint64_t cpu_mask) {
    return apply_mask_to_tid(0, cpu_mask);
}

int droidexe_set_pid_affinity(pid_t pid, uint64_t cpu_mask) {
    int rc = apply_mask_to_tid(pid, cpu_mask);
    // Also apply to every thread under /proc/<pid>/task so spawned Box64/Wine/Unity threads pin cleanly.
    char task_dir_path[128];
    snprintf(task_dir_path, sizeof(task_dir_path), "/proc/%d/task", pid);
    DIR* dir = opendir(task_dir_path);
    if (!dir) {
        return rc;
    }
    struct dirent* entry;
    int pinned = 0;
    while ((entry = readdir(dir)) != NULL) {
        if (entry->d_name[0] == '.') continue;
        pid_t tid = (pid_t)atoi(entry->d_name);
        if (tid > 0 && apply_mask_to_tid(tid, cpu_mask) == 0) {
            pinned++;
        }
    }
    closedir(dir);
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "Pinned pid=%d (%d threads) to mask=0x%llx",
                        pid, pinned, (unsigned long long)cpu_mask);
    return (pinned > 0) ? 0 : rc;
}

int droidexe_probe_kgsl_device(void) {
    return (access("/dev/kgsl-3d0", R_OK | W_OK) == 0) ? 1 : 0;
}
