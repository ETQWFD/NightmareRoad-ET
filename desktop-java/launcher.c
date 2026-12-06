#include <windows.h>
#include <stdio.h>

static void err(const wchar_t *msg) {
    MessageBoxW(NULL, msg, L"NIGTM", MB_ICONERROR | MB_OK);
}

int WINAPI wWinMain(HINSTANCE h, HINSTANCE p, PWSTR cmdline, int show) {
    (void)h; (void)p; (void)cmdline; (void)show;
    wchar_t exe[MAX_PATH];
    DWORD n = GetModuleFileNameW(NULL, exe, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) { err(L"无法定位程序目录。"); return 1; }
    wchar_t *slash = wcsrchr(exe, L'\\');
    if (slash) *slash = 0;

    wchar_t java[MAX_PATH + 32], jar[MAX_PATH + 32], work[MAX_PATH + 32];
    _snwprintf(java, MAX_PATH + 32, L"%ls\\runtime\\bin\\javaw.exe", exe);
    _snwprintf(jar, MAX_PATH + 32, L"%ls\\NIGTM.jar", exe);
    _snwprintf(work, MAX_PATH + 32, L"%ls", exe);

    if (GetFileAttributesW(java) == INVALID_FILE_ATTRIBUTES) {
        err(L"缺少运行环境 runtime\\bin\\javaw.exe。\n请重新安装 NIGTM 桌面版。");
        return 1;
    }
    if (GetFileAttributesW(jar) == INVALID_FILE_ATTRIBUTES) {
        err(L"缺少主程序 NIGTM.jar。\n请重新安装 NIGTM 桌面版。");
        return 1;
    }

    wchar_t cmd[32768];
    _snwprintf(cmd, 32768,
        L"\"%ls\" -XX:MaxRAMPercentage=50 -Dfile.encoding=UTF-8 -Dsun.java2d.dpiaware=true -jar \"%ls\"",
        java, jar);

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si)); si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));
    if (!CreateProcessW(java, cmd, NULL, NULL, FALSE, 0, NULL, work, &si, &pi)) {
        err(L"启动失败：无法创建 Java 进程。");
        return 1;
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return 0;
}
