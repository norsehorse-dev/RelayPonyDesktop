/*
 * RelayPony.exe and relaypony-cli.exe. The app itself is app\relaypony.dll, one native library with
 * everything in it; these two only start it. Two programs because Windows decides from the file
 * whether a program gets a terminal, and one library so the app isn't shipped twice.
 * Built twice by build-native.ps1, the second time with RELAYPONY_CLI defined.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <wchar.h>

typedef int (*run_main_t)(int argc, char **argv);

static int fail(const wchar_t *what, const wchar_t *path, DWORD error) {
    wchar_t text[2048];
    _snwprintf_s(text, 2048, _TRUNCATE, L"%ls\n%ls\n\nWindows error %lu. Installing RelayPony again should fix this.", what, path, error);
#ifdef RELAYPONY_CLI
    fwprintf(stderr, L"%ls\n", text);
#else
    MessageBoxW(NULL, text, L"RelayPony", MB_OK | MB_ICONERROR);
#endif
    return 1;
}

int wmain(int argc, wchar_t **wargv) {
    static wchar_t folder[32768], library[32768];
    DWORD length = GetModuleFileNameW(NULL, folder, 32768);
    if (length == 0 || length >= 32768) return fail(L"RelayPony can't find its own folder.", L"", GetLastError());
    wchar_t *slash = wcsrchr(folder, L'\\');
    if (slash == NULL || slash - folder > 32700) return fail(L"RelayPony can't find its own folder.", folder, 0);
    wcscpy_s(slash, 32768 - (slash - folder), L"\\app");
    _snwprintf_s(library, 32768, _TRUNCATE, L"%ls\\relaypony.dll", folder);

    /* Libraries come from the app's folder and never from the folder a terminal happens to be in. */
    SetDllDirectoryW(folder);
    HMODULE app = LoadLibraryExW(library, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (app == NULL) return fail(L"RelayPony can't load its program file.", library, GetLastError());
    run_main_t run = (run_main_t) GetProcAddress(app, "run_main");
    if (run == NULL) return fail(L"RelayPony's program file is damaged.", library, GetLastError());

    /* The app reads its arguments as UTF-8, so names in any language come through. */
    char **argv = calloc((size_t) argc + 1, sizeof(char *));
    if (argv == NULL) return 1;
    for (int i = 0; i < argc; i++) {
        int size = WideCharToMultiByte(CP_UTF8, 0, wargv[i], -1, NULL, 0, NULL, NULL);
        argv[i] = malloc(size > 0 ? size : 1);
        if (argv[i] == NULL) return 1;
        argv[i][0] = 0;
        if (size > 0) WideCharToMultiByte(CP_UTF8, 0, wargv[i], -1, argv[i], size, NULL, NULL);
    }
    return run(argc, argv);
}
