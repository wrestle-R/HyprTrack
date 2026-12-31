// Microsoft-Windows-Kernel-Network real-time events. Only process names and
// byte totals leave the collector. No trace file, packet data or endpoints.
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

#ifdef HT_TRAFFIC_HELPER
#define HT_API static
#else
#define HT_API extern "C" __declspec(dllexport)
#endif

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
static_assert(sizeof(Row) == 536);

bool sameSession(DWORD pid) {
    DWORD own, other;
    return ProcessIdToSessionId(GetCurrentProcessId(), &own) &&
           ProcessIdToSessionId(pid, &other) && own == other;
}

struct Process {
    Row row;
    HANDLE handle{};
    LONGLONG birth{};
    ~Process() { if (handle) CloseHandle(handle); }
    void identify(DWORD pid) {
        if (pid <= 4) return;
        handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, pid);
        FILETIME created, exit, kernel, user;
        if (!handle || !sameSession(pid) || !GetProcessTimes(handle, &created, &exit, &kernel, &user)) return;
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
        // The pinned process must already have existed when ETW recorded the event.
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

HT_API void ht_stop() {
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

HT_API ULONG ht_start(ULONG* stage) {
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

HT_API int ht_drain(Row* rows, ULONG capacity, ULONG* incomplete) {
    auto p = properties();
    if (!session || finished || ControlTraceW(session, nullptr, &p.trace, EVENT_TRACE_CONTROL_QUERY))
        return -1;
    int count = 0;
    std::lock_guard lock(guard);
    if (capacity < processes.size() + 1) return -2;
    for (auto it = processes.begin(); it != processes.end();) {
        auto& process = it->second;
        auto& row = process.row;
        const bool active = row.rx || row.tx;
        if (active) rows[count++] = row;
        // Reuse live handles only while traffic continues. Drop idle entries
        // after one interval, including processes we could not identify.
        if (active && WaitForSingleObject(process.handle, 0) == WAIT_TIMEOUT) {
            row.rx = row.tx = 0;
            ++it;
        } else {
            it = processes.erase(it);
        }
    }
    if (unknown.rx || unknown.tx) rows[count++] = unknown;
    unknown = {};
    ULONG lost = p.trace.EventsLost + p.trace.RealTimeBuffersLost;
    *incomplete = partial || lost != losses;
    partial = false;
    losses = lost;
    return count;
}

#ifdef HT_TRAFFIC_HELPER
namespace {
struct Handle {
    HANDLE value;
    ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); }
};

// The recorder reads a little-endian header followed by exactly count rows.
// Static storage keeps the maximum frame off the thread's stack.
struct Frame {
    ULONG count, incomplete;
    Row rows[maxProcesses + 1];
};
static_assert(offsetof(Frame, rows) == 8);
Frame frame{};

DWORD recorderPid(const WCHAR* argument) {
    DWORD pid = 0;
    for (; *argument; ++argument) {
        if (*argument < L'0' || *argument > L'9') return 0;
        const DWORD digit = *argument - L'0';
        if (pid > (MAXDWORD - digit) / 10) return 0;
        pid = pid * 10 + digit;
    }
    return pid;
}

DWORD writeFrame(HANDLE pipe, HANDLE recorder, HANDLE completed) {
    OVERLAPPED operation{};
    operation.hEvent = completed;
    const DWORD size = static_cast<DWORD>(offsetof(Frame, rows) + frame.count * sizeof(Row));
    DWORD written = 0;
    if (!WriteFile(pipe, &frame, size, &written, &operation)) {
        const DWORD error = GetLastError();
        if (error != ERROR_IO_PENDING) return error;
        HANDLE waits[] = {recorder, completed};
        // The recorder normally drains the pipe every five seconds.
        const DWORD state = WaitForMultipleObjects(2, waits, FALSE, 7000);
        if (state != WAIT_OBJECT_0 + 1) {
            // A stalled reader must not keep the elevated session alive.
            CancelIoEx(pipe, &operation);
            GetOverlappedResult(pipe, &operation, &written, TRUE);
            return state == WAIT_OBJECT_0 ? ERROR_BROKEN_PIPE : ERROR_TIMEOUT;
        }
        if (!GetOverlappedResult(pipe, &operation, &written, FALSE)) return GetLastError();
    }
    return written == size ? ERROR_SUCCESS : ERROR_WRITE_FAULT;
}

int stream(HANDLE pipe, HANDLE recorder, HANDLE completed) {
    // The zero-initialized first frame acknowledges a successful trace start.
    for (;;) {
        const DWORD error = writeFrame(pipe, recorder, completed);
        if (error == ERROR_BROKEN_PIPE || error == ERROR_NO_DATA || error == ERROR_PIPE_NOT_CONNECTED) return 0;
        if (error) return error;
        const DWORD state = WaitForSingleObject(recorder, 1000);
        if (state == WAIT_OBJECT_0) return 0;
        if (state != WAIT_TIMEOUT) return ERROR_INVALID_HANDLE;
        const int count = ht_drain(frame.rows, ARRAYSIZE(frame.rows), &frame.incomplete);
        if (count < 0) return ERROR_GEN_FAILURE;
        frame.count = static_cast<ULONG>(count);
    }
}
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR argument, int) {
    const DWORD pid = recorderPid(argument);
    if (pid <= 4 || pid == GetCurrentProcessId()) return ERROR_INVALID_PARAMETER;

    // Pin the original process before connecting. Reject a replacement that
    // acquired the PID after this helper launched, and never reconnect.
    Handle recorder{OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid)};
    if (!recorder.value) return GetLastError();
    FILETIME serverStart, helperStart, exit, kernel, user;
    if (!sameSession(pid) ||
        !GetProcessTimes(recorder.value, &serverStart, &exit, &kernel, &user) ||
        !GetProcessTimes(GetCurrentProcess(), &helperStart, &exit, &kernel, &user) ||
        CompareFileTime(&serverStart, &helperStart) > 0) return ERROR_ACCESS_DENIED;

    WCHAR name[64];
    swprintf_s(name, L"\\\\.\\pipe\\HyprTrack.Network.%lu", pid);
    Handle pipe{CreateFileW(name, GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
                            FILE_FLAG_OVERLAPPED | SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION, nullptr)};
    if (pipe.value == INVALID_HANDLE_VALUE) return GetLastError();
    ULONG server;
    if (!GetNamedPipeServerProcessId(pipe.value, &server) || server != pid ||
        WaitForSingleObject(recorder.value, 0) != WAIT_TIMEOUT) return ERROR_ACCESS_DENIED;

    Handle completed{CreateEventW(nullptr, TRUE, FALSE, nullptr)};
    if (!completed.value) return GetLastError();
    ULONG stage;
    const ULONG status = ht_start(&stage);
    if (status != ERROR_SUCCESS) return status;
    const int result = stream(pipe.value, recorder.value, completed.value);
    ht_stop();
    return result;
}
#endif
