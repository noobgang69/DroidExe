#ifndef DROIDEXE_NATIVE_H
#define DROIDEXE_NATIVE_H

#include <stdint.h>
#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

int droidexe_set_pid_affinity(pid_t pid, uint64_t cpu_mask);
int droidexe_set_self_affinity(uint64_t cpu_mask);
int droidexe_chmod_recursive_exec(const char* path);
int droidexe_create_symlink(const char* target, const char* link_path);
int droidexe_kill_process_group(pid_t pgid, int grace_ms);
int droidexe_probe_kgsl_device(void);

#ifdef __cplusplus
}
#endif

#endif // DROIDEXE_NATIVE_H
