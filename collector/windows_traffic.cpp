// Microsoft-Windows-Kernel-Network real-time events. Only process names and
// byte totals cross the DLL boundary. No trace file, packet data or endpoints.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <evntrace.h>
#include <evntcons.h>
#include <atomic>
#include <map>
#include <mutex>
#include <string>
#include <thread>

namespace {
constexpr GUID network = {0x7dd42a49,0x5329,0x4832,{0x8d,0xfd,0x43,0xd9,0x79,0x15,0x3a,0x88}};
struct Properties {
    EVENT_TRACE_PROPERTIES trace{};
    WCHAR name[128]{};
};
struct Row {
    ULONG64 rx{}, tx{};
    WCHAR name[260]{};
};
struct Process {
    Row row;
    HANDLE handle{};
    LONGLONG birth{};
    ~Process() { if (handle) CloseHandle(handle); }
    void identify(DWORD pid) {
        DWORD session;
        if (pid <= 4 || !ProcessIdToSessionId(pid, &session)) return;
        DWORD own;
        // Don't identify applications belonging to other signed-in users.
        if (!ProcessIdToSessionId(GetCurrentProcessId(), &own) || session != own) return;
        handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, pid);
        FILETIME created, exit, kernel, user;
        if (!handle || !GetProcessTimes(handle, &created, &exit, &kernel, &user)) return;
        birth = (LONGLONG(created.dwHighDateTime) << 32) | created.dwLowDateTime;
        WCHAR path[1024];
        DWORD count = ARRAYSIZE(path);
        if (!QueryFullProcessImageNameW(handle, 0, path, &count)) return;
        const auto slash = wcsrchr(path, L'\\');
        const auto base = slash ? slash + 1 : path;
        if (wcslen(base) < ARRAYSIZE(row.name)) wcscpy_s(row.name, base);
    }
};

TRACEHANDLE session{};
TRACEHANDLE reader = INVALID_PROCESSTRACE_HANDLE;
std::thread worker;
std::atomic<bool> finished{false};
std::mutex guard;
std::map<DWORD, Process> processes;
Row unknown;
ULONG losses{};
bool partial{};
constexpr size_t maxProcesses = 4096;

bool loopback(const BYTE* address, bool v6) {
    static const BYTE local[16] = {0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,1};
    static const BYTE mapped[12] = {0,0,0,0,0,0,0,0,0,0,255,255};
    if (!v6) return address[0] == 127;
    return !memcmp(address, local, 16) || (!memcmp(address, mapped, 12) && address[12] == 127);
}

void WINAPI record(PEVENT_RECORD event) {
    const auto& header = event->EventHeader;
    if (!IsEqualGUID(header.ProviderId, network)) return;
    const USHORT id = header.EventDescriptor.Id;
    switch (id) {
        case 10: case 11: case 26: case 27: // TCP send/receive v4/v6
        case 42: case 43: case 58: case 59: // UDP send/receive v4/v6
            break;
        default: return; // exclude retransmits, connect, disconnect and copies
    }
    const bool v6 = (id & 16) != 0;
    if (header.EventDescriptor.Version != 0 || event->UserDataLength < (v6 ? 40 : 16)) {
        std::lock_guard lock(guard);
        partial = true;
        return;
    }
    auto payload = static_cast<const BYTE*>(event->UserData);
    if (loopback(payload + 8, v6) || loopback(payload + (v6 ? 24 : 12), v6)) return;
    // The event header can name a system thread. PID and size in the payload
    // belong to the transfer. ProcessTrace converts timestamps to FILETIME.
    DWORD pid, bytes;
    memcpy(&pid, payload, 4);
    memcpy(&bytes, payload + 4, 4);
    if (!bytes) return;
    std::lock_guard lock(guard);
    auto row = &unknown;
    if (pid > 4 && (processes.size() < maxProcesses || processes.count(pid))) {
        auto [it, inserted] = processes.try_emplace(pid);
        auto& process = it->second;
        if (inserted) process.identify(pid);
        // A handle pins its process object through this short sampling window.
        if (*process.row.name && process.birth <= header.TimeStamp.QuadPart)
            row = &process.row;
    }
    (id & 1 ? row->rx : row->tx) += bytes;
}

Properties properties() {
    Properties p{};
    p.trace.Wnode.BufferSize = sizeof p;
    p.trace.LoggerNameOffset = offsetof(Properties, name);
    p.trace.Wnode.Flags = WNODE_FLAG_TRACED_GUID;
    p.trace.Wnode.ClientContext = 1;
    return p;
}
}

extern "C" __declspec(dllexport) void ht_stop() {
    if (session) {
        auto p = properties();
        ControlTraceW(session, nullptr, &p.trace, EVENT_TRACE_CONTROL_STOP);
        session = 0;
    }
    if (reader != INVALID_PROCESSTRACE_HANDLE) {
        CloseTrace(reader);
        reader = INVALID_PROCESSTRACE_HANDLE;
    }
    if (worker.joinable()) worker.join();
    processes.clear();
    unknown = {};
    partial = false;
    losses = 0;
}

extern "C" __declspec(dllexport) ULONG ht_start(ULONG* stage) {
    *stage = 1;
    if (session) return ERROR_ALREADY_EXISTS;
    DWORD desktop;
    if (!ProcessIdToSessionId(GetCurrentProcessId(), &desktop)) return GetLastError();
    WCHAR name[96];
    swprintf_s(name, L"HyprTrack.Network.%lu", desktop);
    auto p = properties();
    p.trace.BufferSize = 64;
    p.trace.MinimumBuffers = 4;
    p.trace.MaximumBuffers = 64;
    p.trace.FlushTimer = 1;
    p.trace.LogFileMode = EVENT_TRACE_REAL_TIME_MODE | EVENT_TRACE_NO_PER_PROCESSOR_BUFFERING;
    TRACEHANDLE started{};
    ULONG status = StartTraceW(&started, name, &p.trace);
    if (status != ERROR_SUCCESS) return status;
    session = started;
    EVENT_TRACE_LOGFILEW source{};
    source.LoggerName = name;
    source.ProcessTraceMode = PROCESS_TRACE_MODE_REAL_TIME | PROCESS_TRACE_MODE_EVENT_RECORD;
    source.EventRecordCallback = record;
    *stage = 2;
    reader = OpenTraceW(&source);
    if (reader == INVALID_PROCESSTRACE_HANDLE) {
        status = GetLastError();
    } else {
        *stage = 3;
        status = EnableTraceEx2(session, &network, EVENT_CONTROL_CODE_ENABLE_PROVIDER,
                                TRACE_LEVEL_INFORMATION, 0, 0, 0, nullptr);
    }
    if (status == ERROR_SUCCESS) {
        finished = false;
        try {
            worker = std::thread([handle=reader]() mutable {
                ProcessTrace(&handle, 1, nullptr, nullptr);
                finished = true;
            });
        } catch (...) { status = ERROR_NOT_ENOUGH_MEMORY; }
    }
    if (status != ERROR_SUCCESS) ht_stop();
    return status;
}

extern "C" __declspec(dllexport) int ht_drain(Row* rows, ULONG capacity, ULONG* incomplete) {
    auto p = properties();
    if (!session || finished || ControlTraceW(session, nullptr, &p.trace, EVENT_TRACE_CONTROL_QUERY))
        return -1;
    int count = 0;
    std::lock_guard lock(guard);
    if (capacity < processes.size() + 1) return -2;
    for (auto& [pid, process] : processes) {
        if (process.row.rx || process.row.tx) rows[count++] = process.row;
    }
    if (unknown.rx || unknown.tx) rows[count++] = unknown;
    processes.clear();
    unknown = {};
    ULONG lost = p.trace.EventsLost + p.trace.RealTimeBuffersLost;
    *incomplete = partial || lost != losses;
    partial = false;
    losses = lost;
    return count;
}
