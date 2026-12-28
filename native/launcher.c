/* SkyBOT Python 启动器：以独立进程运行内嵌 CPython（官方 Android 构建）。
 * 编译成 PIE 可执行文件，命名 libskybotpython.so 放进 APK 的 lib/arm64-v8a/，
 * Android 会把它解压到 nativeLibraryDir（唯一可执行目录），App 从那里启动它。
 * 同目录的 libpython3.14.so 用 dlopen 加载，再调 Py_BytesMain。
 * 用法和 python 命令行一致：libskybotpython.so -u host.py
 */
#include <dlfcn.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef int (*bytes_main_fn)(int, char **);

int main(int argc, char **argv) {
    char libpath[PATH_MAX];
    const char *envlib = getenv("SKYBOT_LIBPYTHON");
    if (envlib && envlib[0]) {
        snprintf(libpath, sizeof(libpath), "%s", envlib);
    } else {
        char exe[PATH_MAX];
        ssize_t n = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
        if (n > 0) {
            exe[n] = 0;
            char *slash = strrchr(exe, '/');
            if (slash) *slash = 0;
            snprintf(libpath, sizeof(libpath), "%s/libpython3.14.so", exe);
        } else {
            snprintf(libpath, sizeof(libpath), "libpython3.14.so");
        }
    }
    void *h = dlopen(libpath, RTLD_NOW | RTLD_GLOBAL);
    if (!h) {
        fprintf(stderr, "SkyBOT: dlopen libpython failed: %s\n", dlerror());
        return 127;
    }
    bytes_main_fn fn = (bytes_main_fn)dlsym(h, "Py_BytesMain");
    if (!fn) {
        fprintf(stderr, "SkyBOT: Py_BytesMain not found\n");
        return 127;
    }
    return fn(argc, argv);
}
