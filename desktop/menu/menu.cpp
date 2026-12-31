// What Filex adds to the right-click menu of files and folders. Windows only takes a native one for that.
// It shows the devices that the person picked in Settings, and leaves a note for Filex about what goes to whom.
// It never sends anything itself, and never goes on any network.
//
// It lies in "Filex Data\menu\now". Next to that are:
//   menu\devices.txt   who is on the menu: an id, a tab and a name on each line
//   menu\program.txt   where Filex is
//   send\*.txt         the notes: an id on the first line, and then a path on each line

#include <windows.h>
#include <shobjidl_core.h>
#include <shlwapi.h>
#include <atomic>
#include <new>
#include <string>
#include <utility>
#include <vector>

#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "user32.lib")
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "shlwapi.lib")

// Must be the same as in AppxManifest.xml and RightClick.kt.
static const CLSID FILEX = {0x7b0d6c1e, 0x3a52, 0x4c8f, {0x9e, 0x41, 0x5d, 0x0c, 0x7f, 0x0e, 0x2d, 0x5b}};
static HMODULE self;
static std::atomic<long> alive{0};

static std::wstring folder(int up) {
    wchar_t path[MAX_PATH * 4];
    GetModuleFileNameW(self, path, ARRAYSIZE(path));
    std::wstring s = path;
    for (int i = 0; i < up; i++) s = s.substr(0, s.find_last_of(L'\\'));
    return s;
}

static std::vector<std::wstring> lines(const std::wstring& path) {
    std::vector<std::wstring> all;
    HANDLE f = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
    if (f == INVALID_HANDLE_VALUE) return all;
    std::string bytes(64 * 1024, '\0');
    DWORD n = 0;
    if (!ReadFile(f, &bytes[0], (DWORD)bytes.size(), &n, nullptr)) n = 0;
    CloseHandle(f);
    int size = MultiByteToWideChar(CP_UTF8, 0, bytes.data(), (int)n, nullptr, 0);
    std::wstring text(size, L'\0');
    if (size) MultiByteToWideChar(CP_UTF8, 0, bytes.data(), (int)n, &text[0], size);
    for (size_t at = 0; at < text.size();) {
        size_t end = text.find(L'\n', at);
        if (end == std::wstring::npos) end = text.size();
        std::wstring line = text.substr(at, end - at);
        while (!line.empty() && line.back() == L'\r') line.pop_back();
        if (!line.empty()) all.push_back(line);
        at = end + 1;
    }
    return all;
}

using Device = std::pair<std::wstring, std::wstring>;

/** Nobody when Filex isn't there any more, and then nothing shows on the menu. */
static std::vector<Device> devices() {
    std::vector<Device> all;
    auto program = lines(folder(2) + L"\\program.txt");
    if (program.empty() || GetFileAttributesW(program[0].c_str()) == INVALID_FILE_ATTRIBUTES) return all;
    for (auto& line : lines(folder(2) + L"\\devices.txt")) {
        size_t tab = line.find(L'\t');
        if (tab != std::wstring::npos && all.size() < 20) all.emplace_back(line.substr(0, tab), line.substr(tab + 1));
    }
    return all;
}

static HRESULT send(const std::wstring& id, IShellItemArray* items) {
    if (!items) return S_OK;
    DWORD count = 0;
    items->GetCount(&count);
    std::wstring text = id + L"\n";
    for (DWORD i = 0; i < count; i++) {
        IShellItem* item = nullptr;
        if (FAILED(items->GetItemAt(i, &item))) continue;
        PWSTR path = nullptr;
        // Not everything that shows in Explorer is a file, and those are left out.
        if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &path))) {
            text += path;
            text += L"\n";
            CoTaskMemFree(path);
        }
        item->Release();
    }
    int size = WideCharToMultiByte(CP_UTF8, 0, text.data(), (int)text.size(), nullptr, 0, nullptr, nullptr);
    std::string bytes(size, '\0');
    WideCharToMultiByte(CP_UTF8, 0, text.data(), (int)text.size(), &bytes[0], size, nullptr, nullptr);

    std::wstring to = folder(3) + L"\\send";
    CreateDirectoryW(to.c_str(), nullptr);
    GUID guid;
    CoCreateGuid(&guid);
    wchar_t name[64];
    StringFromGUID2(guid, name, ARRAYSIZE(name));
    std::wstring part = to + L"\\" + name + L".part", whole = to + L"\\" + name + L".txt";
    HANDLE f = CreateFileW(part.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return HRESULT_FROM_WIN32(GetLastError());
    DWORD written = 0;
    BOOL ok = WriteFile(f, bytes.data(), (DWORD)bytes.size(), &written, nullptr) && written == bytes.size();
    CloseHandle(f);
    // It gets its name once all of it is there.
    if (!ok || !MoveFileW(part.c_str(), whole.c_str())) return DeleteFileW(part.c_str()), E_FAIL;

    // A Filex that's running finds it by itself. This window is only there to be found, see Ending in Windows.kt.
    if (!FindWindowW(L"STATIC", L"Filex, listening for shutdown")) {
        auto program = lines(folder(2) + L"\\program.txt");
        if (program.empty()) return S_OK;
        // Explorer starts it. Started from here, Windows would keep it apart from its own settings.
        wchar_t windows[MAX_PATH];
        GetWindowsDirectoryW(windows, ARRAYSIZE(windows));
        std::wstring command = std::wstring(L"\"") + windows + L"\\explorer.exe\" \"" + program[0] + L"\"";
        STARTUPINFOW start = {sizeof(start)};
        PROCESS_INFORMATION process = {};
        if (CreateProcessW(nullptr, &command[0], nullptr, nullptr, FALSE, 0, nullptr, windows, &start, &process)) {
            CloseHandle(process.hThread);
            CloseHandle(process.hProcess);
        }
    }
    return S_OK;
}

template <class T> class Counted : public T {
    std::atomic<long> refs{1};
public:
    Counted() { alive++; }
    virtual ~Counted() { alive--; }
    IFACEMETHODIMP QueryInterface(REFIID id, void** out) override {
        if (!out) return E_POINTER;
        *out = nullptr;
        if (id != __uuidof(IUnknown) && id != __uuidof(T)) return E_NOINTERFACE;
        *out = static_cast<T*>(this);
        AddRef();
        return S_OK;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return ++refs; }
    IFACEMETHODIMP_(ULONG) Release() override {
        long left = --refs;
        if (!left) delete this;
        return left;
    }
};

/** In a menu, one & alone would only underline the letter after it. */
static std::wstring shown(std::wstring name) {
    for (size_t at = 0; (at = name.find(L'&', at)) != std::wstring::npos; at += 2) name.insert(at, 1, L'&');
    return name;
}

/** One device, or everything together when [all] isn't empty. */
class Command : public Counted<IExplorerCommand> {
    std::wstring id, title;
    std::vector<Device> all;
    bool first;
public:
    Command(std::wstring id, std::wstring title) : id(std::move(id)), title(std::move(title)), first(false) {}
    explicit Command(std::vector<Device> found) : first(true) {
        // With only one of them, there's nothing to choose.
        if (found.size() == 1) {
            id = found[0].first;
            // Then it's for someone else, and Filex asks who. See RightClick.kt.
            title = id == L"other" ? L"Send with Filex" : L"Send to " + shown(found[0].second);
        } else {
            title = L"Send to\x2026";
            all = std::move(found);
        }
    }
    IFACEMETHODIMP GetTitle(IShellItemArray*, LPWSTR* out) override { return SHStrDupW(title.c_str(), out); }
    IFACEMETHODIMP GetIcon(IShellItemArray*, LPWSTR* out) override {
        *out = nullptr;
        return first ? SHStrDupW((folder(1) + L"\\filex.ico").c_str(), out) : E_NOTIMPL;
    }
    IFACEMETHODIMP GetToolTip(IShellItemArray*, LPWSTR* out) override { *out = nullptr; return E_NOTIMPL; }
    IFACEMETHODIMP GetCanonicalName(GUID* out) override { *out = GUID_NULL; return S_OK; }
    IFACEMETHODIMP GetState(IShellItemArray*, BOOL, EXPCMDSTATE* out) override {
        *out = first && id.empty() && all.empty() ? ECS_HIDDEN : ECS_ENABLED;
        return S_OK;
    }
    IFACEMETHODIMP Invoke(IShellItemArray* items, IBindCtx*) override { return id.empty() ? S_OK : send(id, items); }
    IFACEMETHODIMP GetFlags(EXPCMDFLAGS* out) override { *out = all.empty() ? ECF_DEFAULT : ECF_HASSUBCOMMANDS; return S_OK; }
    IFACEMETHODIMP EnumSubCommands(IEnumExplorerCommand** out) override;
};

class Commands : public Counted<IEnumExplorerCommand> {
    std::vector<Device> all;
    size_t at = 0;
public:
    explicit Commands(std::vector<Device> all) : all(std::move(all)) {}
    IFACEMETHODIMP Next(ULONG many, IExplorerCommand** out, ULONG* got) override {
        ULONG n = 0;
        for (; n < many && at < all.size(); n++, at++) {
            out[n] = new (std::nothrow) Command(all[at].first, shown(all[at].second));
            if (!out[n]) break;
        }
        if (got) *got = n;
        return n == many ? S_OK : S_FALSE;
    }
    IFACEMETHODIMP Skip(ULONG many) override { at += many; return at < all.size() ? S_OK : S_FALSE; }
    IFACEMETHODIMP Reset() override { at = 0; return S_OK; }
    IFACEMETHODIMP Clone(IEnumExplorerCommand** out) override { *out = nullptr; return E_NOTIMPL; }
};

HRESULT Command::EnumSubCommands(IEnumExplorerCommand** out) {
    *out = nullptr;
    if (all.empty()) return E_NOTIMPL;
    *out = new (std::nothrow) Commands(all);
    return *out ? S_OK : E_OUTOFMEMORY;
}

class Factory : public Counted<IClassFactory> {
public:
    IFACEMETHODIMP CreateInstance(IUnknown* outer, REFIID id, void** out) override {
        *out = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto command = new (std::nothrow) Command(devices());
        if (!command) return E_OUTOFMEMORY;
        HRESULT result = command->QueryInterface(id, out);
        command->Release();
        return result;
    }
    IFACEMETHODIMP LockServer(BOOL lock) override { lock ? alive++ : alive--; return S_OK; }
};

STDAPI DllGetClassObject(REFCLSID which, REFIID id, void** out) {
    *out = nullptr;
    if (which != FILEX) return CLASS_E_CLASSNOTAVAILABLE;
    auto factory = new (std::nothrow) Factory();
    if (!factory) return E_OUTOFMEMORY;
    HRESULT result = factory->QueryInterface(id, out);
    factory->Release();
    return result;
}

STDAPI DllCanUnloadNow() { return alive ? S_FALSE : S_OK; }

BOOL APIENTRY DllMain(HMODULE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        self = module;
        DisableThreadLibraryCalls(module);
    }
    return TRUE;
}
