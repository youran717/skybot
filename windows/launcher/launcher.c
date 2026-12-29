/* SkyBOT Windows 免安装启动器
 * exe 尾部附加一个 stored（不压缩）zip payload：runtime/（Python embeddable）
 * + app/（应用代码）。首次运行解压到 exe 同目录 skybot-data，之后版本一致
 * 就直接拉起 runtime\pythonw.exe app\main.py。配置数据都在 skybot-data，
 * 更新 exe 只覆盖 runtime/app，不动用户数据。
 * 同一份代码可在 Linux 编译测试解压逻辑（SKYBOT_LAUNCH=1 时 exec python3）。
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <sys/stat.h>

#define SKYBOT_VERSION "0.2.2-test"
#define PAYLOAD_MARKER "SKYBOT_PAYLOAD_V1"

#ifdef _WIN32
#include <windows.h>
#include <direct.h>
#define PATH_SEP '\\'
#else
#include <unistd.h>
#include <limits.h>
#include <errno.h>
#define PATH_SEP '/'
#endif

static uint32_t crc_table[256];
static int crc_ready = 0;
static uint32_t crc32_of(const unsigned char *buf, size_t len) {
    if (!crc_ready) {
        for (uint32_t n = 0; n < 256; n++) {
            uint32_t c = n;
            for (int k = 0; k < 8; k++)
                c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            crc_table[n] = c;
        }
        crc_ready = 1;
    }
    uint32_t c = 0xFFFFFFFFu;
    for (size_t i = 0; i < len; i++)
        c = crc_table[(c ^ buf[i]) & 0xFF] ^ (c >> 8);
    return c ^ 0xFFFFFFFFu;
}

static uint16_t rd16(const unsigned char *p) { return p[0] | (p[1] << 8); }
static uint32_t rd32(const unsigned char *p) {
    return p[0] | (p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

/* 建目录（含父级），path 用 '/' 分隔的相对或绝对路径 */
static void mkdirs(char *path) {
    for (char *p = path + 1; *p; p++) {
        if (*p == '/' || *p == '\\') {
            char save = *p;
            *p = 0;
#ifdef _WIN32
            _mkdir(path);
#else
            mkdir(path, 0755);
#endif
            *p = save;
        }
    }
#ifdef _WIN32
    _mkdir(path);
#else
    mkdir(path, 0755);
#endif
}

static int write_file(const char *path, const unsigned char *data, size_t len) {
    char dir[4096];
    snprintf(dir, sizeof(dir), "%s", path);
    char *slash = strrchr(dir, '/');
    char *bslash = strrchr(dir, '\\');
    if (bslash > slash) slash = bslash;
    if (slash) { *slash = 0; mkdirs(dir); }
    FILE *f = fopen(path, "wb");
    if (!f) return -1;
    if (len && fwrite(data, 1, len, f) != len) { fclose(f); return -1; }
    fclose(f);
    return 0;
}

/* 从 exe 尾部 zip 解压到 dest_dir，返回解压文件数，失败 -1 */
static int extract_payload(FILE *f, const char *dest_dir) {
    if (!f) return -1;
    fseek(f, 0, SEEK_END);
    long size = ftell(f);
    if (size < 22) { fclose(f); return -1; }
    long tail_len = size > 65557 ? 65557 : size;
    unsigned char *tail = malloc(tail_len);
    fseek(f, size - tail_len, SEEK_SET);
    if (fread(tail, 1, tail_len, f) != (size_t)tail_len) { fclose(f); free(tail); return -1; }
    /* 找 EOCD */
    long eocd = -1;
    for (long i = tail_len - 22; i >= 0; i--) {
        if (rd32(tail + i) == 0x06054b50u) { eocd = i; break; }
    }
    if (eocd < 0) { fclose(f); free(tail); return -1; }
    uint16_t count = rd16(tail + eocd + 10);
    uint32_t cd_size = rd32(tail + eocd + 12);
    uint32_t cd_off = rd32(tail + eocd + 16);
    /* zip 数据在 exe 中的起始偏移 = EOCD位置 - cd_size - cd_off */
    long eocd_abs = size - tail_len + eocd;
    long zip_base = eocd_abs - (long)cd_size - (long)cd_off;
    if (zip_base < 0) { fclose(f); free(tail); return -1; }
    unsigned char *cd = malloc(cd_size);
    fseek(f, zip_base + cd_off, SEEK_SET);
    if (fread(cd, 1, cd_size, f) != cd_size) { fclose(f); free(tail); free(cd); return -1; }
    free(tail);

    int done = 0;
    uint32_t pos = 0;
    for (int i = 0; i < count; i++) {
        if (pos + 46 > cd_size || rd32(cd + pos) != 0x02014b50u) break;
        uint16_t method = rd16(cd + pos + 10);
        uint32_t crc = rd32(cd + pos + 16);
        uint32_t comp_size = rd32(cd + pos + 20);
        uint16_t name_len = rd16(cd + pos + 28);
        uint16_t extra_len = rd16(cd + pos + 30);
        uint16_t comment_len = rd16(cd + pos + 32);
        uint32_t local_off = rd32(cd + pos + 42);
        char name[1024];
        if (name_len >= sizeof(name)) { fclose(f); free(cd); return -1; }
        memcpy(name, cd + pos + 46, name_len);
        name[name_len] = 0;
        pos += 46 + name_len + extra_len + comment_len;
        if (method != 0) { fclose(f); free(cd); return -1; } /* 只支持 stored */
        if (name_len && name[name_len - 1] == '/') continue;  /* 目录 */
        if (strstr(name, "..")) continue;                     /* 防穿越 */
        /* 读 local header 定位数据 */
        unsigned char lh[30];
        fseek(f, zip_base + local_off, SEEK_SET);
        if (fread(lh, 1, 30, f) != 30 || rd32(lh) != 0x04034b50u) {
            fclose(f); free(cd); return -1;
        }
        long data_off = zip_base + local_off + 30 + rd16(lh + 26) + rd16(lh + 28);
        unsigned char *data = malloc(comp_size ? comp_size : 1);
        fseek(f, data_off, SEEK_SET);
        if (comp_size && fread(data, 1, comp_size, f) != comp_size) {
            free(data); fclose(f); free(cd); return -1;
        }
        if (crc32_of(data, comp_size) != crc) {
            free(data); fclose(f); free(cd); return -1;
        }
        char out[4096];
        snprintf(out, sizeof(out), "%s/%s", dest_dir, name);
        if (write_file(out, data, comp_size) != 0) {
            free(data); fclose(f); free(cd); return -2;
        }
        free(data);
        done++;
    }
    fclose(f);
    free(cd);
    return done;
}

static int read_version_marker(const char *data_dir, char *buf, size_t cap) {
    char path[4096];
    snprintf(path, sizeof(path), "%s/.version", data_dir);
    FILE *f = fopen(path, "rb");
    if (!f) return -1;
    size_t n = fread(buf, 1, cap - 1, f);
    fclose(f);
    buf[n] = 0;
    return 0;
}

#ifdef _WIN32
static void show_error(const wchar_t *msg) {
    MessageBoxW(NULL, msg, L"SkyBOT", MB_OK | MB_ICONERROR);
}
int WINAPI WinMain(HINSTANCE inst, HINSTANCE prev, LPSTR cmdline, int show) {
    (void)inst; (void)prev; (void)cmdline; (void)show;
    wchar_t exe_w[MAX_PATH];
    if (!GetModuleFileNameW(NULL, exe_w, MAX_PATH)) return 1;
    wchar_t dir_w[MAX_PATH];
    wcsncpy(dir_w, exe_w, MAX_PATH);
    wchar_t *slash = wcsrchr(dir_w, L'\\');
    if (slash) *slash = 0;
    /* 转 UTF-8 给文件操作（fopen 在 Windows 用 ANSI 代码页，中文路径可能出问题，
       所以解压目标用宽字符当前目录 + 相对路径 skybot-data） */
    SetCurrentDirectoryW(dir_w);

    const char *data_dir = "skybot-data";
    char marker[128] = "";
    int need_extract = read_version_marker(data_dir, marker, sizeof(marker)) != 0 ||
                       strcmp(marker, SKYBOT_VERSION) != 0;
    if (need_extract) {
        char dd[64];
        snprintf(dd, sizeof(dd), "%s", data_dir);
        mkdirs(dd);
        int n = extract_payload(_wfopen(exe_w, L"rb"), data_dir);
        if (n < 0) {
            show_error(L"SkyBOT 首次解压失败。\n\n中文提示：请把 exe 放到一个能写文件的"
                       L"文件夹里（不要放系统目录），如果 SkyBOT 正在运行先退出再试。");
            return 1;
        }
        char vpath[256];
        snprintf(vpath, sizeof(vpath), "%s/.version", data_dir);
        write_file(vpath, (const unsigned char *)SKYBOT_VERSION,
                   strlen(SKYBOT_VERSION));
    }

    wchar_t data_w[MAX_PATH], exe_env[MAX_PATH + 32];
    _snwprintf(data_w, MAX_PATH, L"%s\\skybot-data", dir_w);
    SetEnvironmentVariableW(L"SKYBOT_DATA_DIR", data_w);
    SetEnvironmentVariableW(L"SKYBOT_EXE", exe_w);
    wchar_t pythonw[MAX_PATH], main_py[MAX_PATH], cmd[MAX_PATH * 3];
    _snwprintf(pythonw, MAX_PATH, L"%s\\skybot-data\\runtime\\pythonw.exe", dir_w);
    _snwprintf(main_py, MAX_PATH, L"%s\\skybot-data\\app\\main.py", dir_w);
    _snwprintf(cmd, MAX_PATH * 3, L"\"%s\" \"%s\" --data-dir \"%s\"",
               pythonw, main_py, data_w);
    (void)exe_env;
    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    memset(&si, 0, sizeof(si));
    si.cb = sizeof(si);
    memset(&pi, 0, sizeof(pi));
    if (!CreateProcessW(pythonw, cmd, NULL, NULL, FALSE, 0, NULL, dir_w, &si, &pi)) {
        show_error(L"SkyBOT 启动失败：拉不起内置 Python。\n\n中文提示："
                   L"删掉 exe 同目录的 skybot-data\\runtime 和 skybot-data\\app "
                   L"文件夹，再双击 exe 重新解压；配置数据不在这两个文件夹里，不会丢。");
        return 1;
    }
    CloseHandle(pi.hProcess);
    CloseHandle(pi.hThread);
    return 0;
}
#else
int main(int argc, char **argv) {
    char exe_path[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", exe_path, sizeof(exe_path) - 1);
    if (len < 0) { fprintf(stderr, "找不到自己\n"); return 1; }
    exe_path[len] = 0;
    char dir[PATH_MAX];
    snprintf(dir, sizeof(dir), "%s", exe_path);
    char *slash = strrchr(dir, '/');
    if (slash) *slash = 0;
    char data_dir[PATH_MAX];
    snprintf(data_dir, sizeof(data_dir), "%s/skybot-data", dir);
    char marker[128] = "";
    if (read_version_marker(data_dir, marker, sizeof(marker)) != 0 ||
        strcmp(marker, SKYBOT_VERSION) != 0) {
        char dd[PATH_MAX];
        snprintf(dd, sizeof(dd), "%s", data_dir);
        mkdirs(dd);
        int n = extract_payload(fopen(exe_path, "rb"), data_dir);
        if (n < 0) { fprintf(stderr, "解压失败 %d\n", n); return 1; }
        printf("已解压 %d 个文件到 %s\n", n, data_dir);
        char vpath[PATH_MAX];
        snprintf(vpath, sizeof(vpath), "%s/.version", data_dir);
        write_file(vpath, (const unsigned char *)SKYBOT_VERSION,
                   strlen(SKYBOT_VERSION));
    } else {
        printf("版本一致，跳过解压\n");
    }
    if (getenv("SKYBOT_LAUNCH")) {
        char main_py[PATH_MAX];
        snprintf(main_py, sizeof(main_py), "%s/app/main.py", data_dir);
        setenv("SKYBOT_DATA_DIR", data_dir, 1);
        setenv("SKYBOT_EXE", exe_path, 1);
        execlp("python3", "python3", main_py, "--data-dir", data_dir,
               "--no-browser", (char *)NULL);
        perror("exec python3");
        return 1;
    }
    (void)argc; (void)argv;
    return 0;
}
#endif
