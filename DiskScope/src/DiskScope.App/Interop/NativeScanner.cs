// NativeScanner.cs — ScannerCore.dll (core/scanner_api.h) P/Invoke 바인딩
//  * 모든 문자열은 UTF-8, char* 를 돌려받는 함수는 ds_free_buffer 로 해제한다.
//  * 진행률은 100ms 스로틀(DispatcherTimer)로 폴링하고, 결과 JSON 은 재가공하지 않고 그대로 JS 에 전달한다.
using System.IO;
using System.Runtime.InteropServices;

namespace DiskScope.Interop;

public sealed class NativeScanner : IDisposable
{
    private const string Dll = "ScannerCore.dll";

    // ---- C ABI 상수 (core/include/scanner_api.h 와 일치) ----
    public const int DS_STATE_IDLE = 0;
    public const int DS_STATE_SCANNING = 1;
    public const int DS_STATE_COMPLETED = 2;
    public const int DS_STATE_CANCELLED = 3;
    public const int DS_STATE_FAILED = 4;

    public const uint DS_SCAN_FLAG_ALLOW_MFT = 0x0001;
    public const uint DS_SCAN_FLAG_USN_PREPASS = 0x0002;

    public const uint DS_CAT_ORPHAN_APPDATA = 0x00000400;
    public const uint DS_NODE_INVALID = 0xFFFFFFFF;

    public const uint DS_SEARCH_INCLUDE_FILES = 0x0001;
    public const uint DS_SEARCH_INCLUDE_DIRS = 0x0002;
    public const uint DS_SEARCH_MATCH_PATH = 0x0004;
    public const uint DS_SEARCH_INCLUDE_SCOPE = 0x0008;
    public const uint DS_SEARCH_INCLUDE_PATH = 0x0010;

    // v3 노드 플래그 (scanner_api.h DS_FLAG_*)
    public const uint DS_FLAG_SPARSE = 0x0100;
    public const uint DS_FLAG_CLOUD_RECALL = 0x0200;
    public const uint DS_FLAG_OFFLINE = 0x0400;

    [StructLayout(LayoutKind.Sequential)]
    public struct DsScanOptions
    {
        public uint Flags;
        public uint ThreadCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct DsProgress
    {
        public int State;
        public int ErrorCode;
        public uint Percent;
        public uint HasPath;
        public ulong ItemsScanned;
        public ulong FilesScanned;
        public ulong DirsScanned;
        public ulong BytesSeen;
        public ulong ElapsedMs;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct DsSearchQueryRaw
    {
        public IntPtr Substring;
        public IntPtr Extension;
        public IntPtr PathPrefix;
        public uint CategoryMask;
        public uint Scope;
        public uint Flags;
        public uint SortMode;
        public uint MaxResults;
        public uint Offset;
        public ulong MinSize;
        public ulong MaxSize;
        public ulong MaxMtimeMs;
    }

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_create")]
    private static extern IntPtr ds_create();

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_destroy")]
    private static extern void ds_destroy(IntPtr h);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_scan_start")]
    private static extern int ds_scan_start(IntPtr h, [MarshalAs(UnmanagedType.LPUTF8Str)] string volume, DsScanOptions options);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_scan_cancel")]
    private static extern void ds_scan_cancel(IntPtr h);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_scan_wait")]
    private static extern int ds_scan_wait(IntPtr h, uint timeoutMs);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_progress")]
    private static extern int ds_get_progress(IntPtr h, out DsProgress outProgress);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_current_path")]
    private static extern uint ds_get_current_path(IntPtr h, IntPtr buf, uint bufLen);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_volume_stats")]
    private static extern IntPtr ds_get_volume_stats(IntPtr h);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_list_volumes")]
    private static extern IntPtr ds_list_volumes();

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_children")]
    private static extern IntPtr ds_get_children(IntPtr h, uint parent, int offset, int limit, uint sortMode);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_node_info")]
    private static extern IntPtr ds_get_node_info(IntPtr h, uint node);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_node_path")]
    private static extern IntPtr ds_get_node_path(IntPtr h, uint node);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_lookup_path_info")]
    private static extern IntPtr ds_lookup_path_info(IntPtr h, [MarshalAs(UnmanagedType.LPUTF8Str)] string pathUtf8);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_search")]
    private static extern IntPtr ds_search(IntPtr h, ref DsSearchQueryRaw query);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_treemap_slice")]
    private static extern IntPtr ds_get_treemap_slice(IntPtr h, uint node, uint maxDepth, uint maxChildren, double minFraction);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_extension_stats")]
    private static extern IntPtr ds_get_extension_stats(IntPtr h, uint topN);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_age_histogram")]
    private static extern IntPtr ds_get_age_histogram(IntPtr h, uint scope, ulong nowMs);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_scan_issues")]
    private static extern IntPtr ds_get_scan_issues(IntPtr h, uint offset, uint limit);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_tag_category_by_names")]
    private static extern int ds_tag_category_by_names(IntPtr h, [MarshalAs(UnmanagedType.LPUTF8Str)] string basePathUtf8, IntPtr namesArray, uint count, uint category);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_free_buffer")]
    private static extern void ds_free_buffer(IntPtr p);

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl, EntryPoint = "ds_get_last_error")]
    private static extern IntPtr ds_get_last_error(IntPtr h);

    private IntPtr _handle;
    private bool _disposed;

    private NativeScanner(IntPtr handle) => _handle = handle;

    /// <summary>ScannerCore.dll 이 로드 가능한지 확인한다.</summary>
    public static bool IsAvailable()
    {
        if (!OperatingSystem.IsWindows()) return false;
        try
        {
            var local = Path.Combine(AppContext.BaseDirectory, Dll);
            if (File.Exists(local) && NativeLibrary.TryLoad(local, out _)) return true;
            return NativeLibrary.TryLoad(Dll, typeof(NativeScanner).Assembly, null, out _);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>네이티브 세션 생성. DLL 이 없으면 null (호출측은 데모 모드로 동작).</summary>
    public static NativeScanner? TryCreate()
    {
        if (!IsAvailable()) return null;
        try
        {
            var h = ds_create();
            return h == IntPtr.Zero ? null : new NativeScanner(h);
        }
        catch
        {
            return null;
        }
    }

    private static string TakeString(IntPtr p)
    {
        if (p == IntPtr.Zero) return string.Empty;
        try
        {
            return Marshal.PtrToStringUTF8(p) ?? string.Empty;
        }
        finally
        {
            ds_free_buffer(p);
        }
    }

    private string TakeJson(IntPtr p)
    {
        var s = TakeString(p);
        return string.IsNullOrWhiteSpace(s) ? "null" : s;
    }

    // ---- 스캔 제어 ----
    public int ScanStart(string volume, uint flags = DS_SCAN_FLAG_ALLOW_MFT, uint threads = 0)
    {
        var opt = new DsScanOptions { Flags = flags, ThreadCount = threads };
        return ds_scan_start(_handle, volume, opt);
    }

    public void ScanCancel() => ds_scan_cancel(_handle);

    public int ScanWait(uint timeoutMs) => ds_scan_wait(_handle, timeoutMs);

    public DsProgress GetProgress()
    {
        ds_get_progress(_handle, out var p);
        return p;
    }

    public string GetCurrentPath()
    {
        var need = ds_get_current_path(_handle, IntPtr.Zero, 0);
        if (need <= 1) return string.Empty;
        var buf = Marshal.AllocHGlobal((int)need);
        try
        {
            ds_get_current_path(_handle, buf, need);
            return Marshal.PtrToStringUTF8(buf) ?? string.Empty;
        }
        finally
        {
            Marshal.FreeHGlobal(buf);
        }
    }

    public string GetLastError() => TakeString(ds_get_last_error(_handle));

    // ---- 결과 JSON (원문 그대로 JS 로 전달) ----
    public string GetVolumeStatsJson() => TakeJson(ds_get_volume_stats(_handle));

    public static string ListVolumesJson()
    {
        var p = ds_list_volumes();
        if (p == IntPtr.Zero) return "[]";
        var s = Marshal.PtrToStringUTF8(p) ?? "[]";
        ds_free_buffer(p);
        return s;
    }

    public string GetChildrenJson(uint parent, int offset, int limit, uint sortMode) =>
        TakeJson(ds_get_children(_handle, parent, offset, limit, sortMode));

    public string GetNodeInfoJson(uint node) => TakeJson(ds_get_node_info(_handle, node));

    public string GetNodePath(uint node) => TakeString(ds_get_node_path(_handle, node));

    public string LookupPathInfoJson(string path) => TakeJson(ds_lookup_path_info(_handle, path));

    public string GetTreemapSliceJson(uint node, uint maxDepth, uint maxChildren, double minFraction) =>
        TakeJson(ds_get_treemap_slice(_handle, node, maxDepth, maxChildren, minFraction));

    public string GetExtensionStatsJson(uint topN) => TakeJson(ds_get_extension_stats(_handle, topN));

    public string GetAgeHistogramJson(uint scope, ulong nowMs) => TakeJson(ds_get_age_histogram(_handle, scope, nowMs));

    public string GetScanIssuesJson(uint offset, uint limit) => TakeJson(ds_get_scan_issues(_handle, offset, limit));

    public string SearchJson(string? substring, string? extension, uint categoryMask, uint scope, uint flags,
                             uint sortMode, uint maxResults, uint offset, ulong minSize, ulong maxSize,
                             ulong maxMtimeMs = 0)
    {
        IntPtr pSub = IntPtr.Zero, pExt = IntPtr.Zero;
        try
        {
            if (!string.IsNullOrEmpty(substring)) pSub = Marshal.StringToCoTaskMemUTF8(substring);
            if (!string.IsNullOrEmpty(extension)) pExt = Marshal.StringToCoTaskMemUTF8(extension);
            var q = new DsSearchQueryRaw
            {
                Substring = pSub,
                Extension = pExt,
                PathPrefix = IntPtr.Zero,
                CategoryMask = categoryMask,
                Scope = scope,
                Flags = flags,
                SortMode = sortMode,
                MaxResults = maxResults,
                Offset = offset,
                MinSize = minSize,
                MaxSize = maxSize,
                MaxMtimeMs = maxMtimeMs
            };
            return TakeJson(ds_search(_handle, ref q));
        }
        finally
        {
            if (pSub != IntPtr.Zero) Marshal.FreeCoTaskMem(pSub);
            if (pExt != IntPtr.Zero) Marshal.FreeCoTaskMem(pExt);
        }
    }

    /// <summary>basePath 직계 하위 폴더 중 names 와 일치하는 폴더의 서브트리에 category 비트를 부여한다 (고아 AppData 태깅).</summary>
    public int TagCategoryByNames(string basePath, IReadOnlyList<string> names, uint category)
    {
        var n = names.Count;
        if (n == 0) return 0;
        var array = Marshal.AllocHGlobal(IntPtr.Size * n);
        var allocated = new List<IntPtr>(n);
        try
        {
            for (var i = 0; i < n; i++)
            {
                var ptr = Marshal.StringToCoTaskMemUTF8(names[i]);
                allocated.Add(ptr);
                Marshal.WriteIntPtr(array, i * IntPtr.Size, ptr);
            }
            return ds_tag_category_by_names(_handle, basePath, array, (uint)n, category);
        }
        finally
        {
            foreach (var p in allocated) Marshal.FreeCoTaskMem(p);
            Marshal.FreeHGlobal(array);
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        if (_handle != IntPtr.Zero)
        {
            ds_destroy(_handle);
            _handle = IntPtr.Zero;
        }
        GC.SuppressFinalize(this);
    }

    ~NativeScanner()
    {
        if (_handle != IntPtr.Zero)
        {
            try { ds_destroy(_handle); } catch { /* 프로세스 종료 중 */ }
            _handle = IntPtr.Zero;
        }
    }
}
