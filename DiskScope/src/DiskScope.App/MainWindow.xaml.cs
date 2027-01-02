// MainWindow.xaml.cs — WebView2 호스트 + JS ↔ C# 메시지 브리지
//
//  JS → C# : { id, cmd, payload }            C# → JS : { id, ok:true, data } | { id, ok:false, error }
//  C# → JS 이벤트 : { event:"scanProgress", data:{ state, percent, itemsScanned, bytesSeen, elapsedMs, path, error? } }
//
//  네이티브 ScannerCore.dll 이 없으면 브리지가 init 에서 mode:"demo" 를 알려 주고, web/index.html 을
//  일반 브라우저로 연 것과 동일하게 mock_data.js 로 완전히 동작한다.
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Windows;
using System.Windows.Threading;
using DiskScope.Interop;
using DiskScope.Services;
using Microsoft.Web.WebView2.Core;
using Microsoft.Win32;

namespace DiskScope;

public partial class MainWindow : Window
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    private NativeScanner? _scanner;
    private AppDataMapper? _mapper;
    private readonly SnapshotStore _snapshots = new();
    private bool _dupBusy;
    private DispatcherTimer? _progressTimer;
    private bool _scanning;
    private string _volume = "C:";
    private string? _appDataMapCacheJson;
    private string _webRoot = string.Empty;
    private bool _webViewReady;

    public MainWindow()
    {
        InitializeComponent();
        try { WebView.DefaultBackgroundColor = System.Drawing.Color.FromArgb(0x0A, 0x0E, 0x13); } catch { /* 구버전 WebView2 SDK */ }
        _mapper = AppDataMapper.TryLoad(Path.Combine(AppContext.BaseDirectory, "assets", "appdata_rules.json"));
        Loaded += async (_, _) => await InitializeWebViewAsync();
        Closing += (_, _) =>
        {
            _progressTimer?.Stop();
            _scanner?.Dispose();
            _scanner = null;
        };
    }

    // ───────────────────────────────────────────────────────────────────
    // WebView2 초기화
    // ───────────────────────────────────────────────────────────────────
    private static string ResolveWebRoot()
    {
        // 1) 빌드 출력 폴더의 web\   2) 소스 트리(개발 중 실행)의 web\   순으로 탐색
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        for (var i = 0; i < 8 && dir != null; i++, dir = dir.Parent)
        {
            var candidate = Path.Combine(dir.FullName, "web");
            if (File.Exists(Path.Combine(candidate, "index.html"))) return candidate;
        }
        var local = Path.Combine(AppContext.BaseDirectory, "web");
        return File.Exists(Path.Combine(local, "index.html")) ? local : string.Empty;
    }

    private async Task InitializeWebViewAsync()
    {
        try
        {
            _webRoot = ResolveWebRoot();
            if (_webRoot.Length == 0)
            {
                ShowFallback("WebUI 파일(web\\index.html)을 찾을 수 없습니다.\n" +
                             "프로젝트를 빌드할 때 web 폴더가 출력 디렉터리의 web\\ 로 복사되어야 합니다.");
                return;
            }

            var userDataFolder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DiskScope", "WebView2");
            Directory.CreateDirectory(userDataFolder);

            var env = await CoreWebView2Environment.CreateAsync(null, userDataFolder);
            await WebView.EnsureCoreWebView2Async(env);

            var core = WebView.CoreWebView2;
            core.Settings.IsStatusBarEnabled = false;
            core.Settings.AreDefaultScriptDialogsEnabled = true;   // 휴지통 이동 confirm() 대화상자
            core.Settings.IsWebMessageEnabled = true;
            core.Settings.IsZoomControlEnabled = false;
            core.Settings.AreDevToolsEnabled = true;               // F12 개발자 도구 (릴리스에서도 유지)
            core.SetVirtualHostNameToFolderMapping("diskscope.local", _webRoot, CoreWebView2HostResourceAccessKind.Allow);
            core.WebMessageReceived += OnWebMessageReceived;

            _webViewReady = true;
            FallbackPanel.Visibility = Visibility.Collapsed;
            core.Navigate("https://diskscope.local/index.html");

            // 네이티브 코어 (DLL 없으면 null → JS 가 자동으로 데모 모드로 전환)
            _scanner = NativeScanner.TryCreate();

            _progressTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(100) };
            _progressTimer.Tick += OnProgressTick;
            _progressTimer.Start();
        }
        catch (WebView2RuntimeNotFoundException)
        {
            ShowFallback("Microsoft Edge WebView2 Runtime 이 설치되어 있지 않습니다.\n" +
                         "아래 버튼으로 설치한 뒤 다시 시도해 주세요.");
        }
        catch (Exception ex)
        {
            ShowFallback("WebView2 초기화에 실패했습니다.\n" + ex.Message);
        }
    }

    private void ShowFallback(string message)
    {
        FallbackText.Text = message;
        FallbackPanel.Visibility = Visibility.Visible;
    }

    private async void RetryButton_Click(object sender, RoutedEventArgs e)
    {
        FallbackPanel.Visibility = Visibility.Collapsed;
        await InitializeWebViewAsync();
    }

    private void InstallRuntime_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo("https://go.microsoft.com/fwlink/p/?LinkId=2124703") { UseShellExecute = true });
        }
        catch { /* 브라우저 실행 실패 무시 */ }
    }

    // ───────────────────────────────────────────────────────────────────
    // 진행률 → JS 푸시 (100ms 스로틀)
    // ───────────────────────────────────────────────────────────────────
    private void OnProgressTick(object? sender, EventArgs e)
    {
        if (!_scanning || _scanner == null || !_webViewReady) return;
        NativeScanner.DsProgress p;
        try
        {
            p = _scanner.GetProgress();
        }
        catch
        {
            _scanning = false;
            return;
        }

        if (p.State != NativeScanner.DS_STATE_SCANNING) _scanning = false;

        var path = p.HasPath != 0 ? _scanner.GetCurrentPath() : string.Empty;
        var err = p.State == NativeScanner.DS_STATE_FAILED ? _scanner.GetLastError() : string.Empty;

        var sb = new StringBuilder(256);
        sb.Append("{\"event\":\"scanProgress\",\"data\":{\"state\":").Append(p.State)
          .Append(",\"errorCode\":").Append(p.ErrorCode)
          .Append(",\"percent\":").Append(p.Percent)
          .Append(",\"itemsScanned\":").Append(p.ItemsScanned)
          .Append(",\"filesScanned\":").Append(p.FilesScanned)
          .Append(",\"dirsScanned\":").Append(p.DirsScanned)
          .Append(",\"bytesSeen\":").Append(p.BytesSeen)
          .Append(",\"elapsedMs\":").Append(p.ElapsedMs)
          .Append(",\"path\":").Append(JsonSerializer.Serialize(path, JsonOpts));
        if (err.Length > 0) sb.Append(",\"error\":").Append(JsonSerializer.Serialize(err, JsonOpts));
        sb.Append("}}");
        PostRaw(sb.ToString());
    }

    // ───────────────────────────────────────────────────────────────────
    // JS 메시지 수신 / 응답
    // ───────────────────────────────────────────────────────────────────
    private void PostRaw(string json)
    {
        try { WebView.CoreWebView2?.PostWebMessageAsJson(json); }
        catch { /* 창 종료 중 */ }
    }

    private void Respond(long id, string dataJson)
    {
        if (string.IsNullOrWhiteSpace(dataJson)) dataJson = "null";
        PostRaw("{\"id\":" + id + ",\"ok\":true,\"data\":" + dataJson + "}");
    }

    private void RespondError(long id, string message)
    {
        PostRaw("{\"id\":" + id + ",\"ok\":false,\"error\":" + JsonSerializer.Serialize(message ?? string.Empty, JsonOpts) + "}");
    }

    private void OnWebMessageReceived(object? sender, CoreWebView2WebMessageReceivedEventArgs e)
    {
        string json;
        try
        {
            json = e.TryGetWebMessageAsString();
        }
        catch
        {
            return;
        }
        if (string.IsNullOrWhiteSpace(json)) return;

        long id = 0;
        var cmd = string.Empty;
        JsonElement payload = default;
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.TryGetProperty("id", out var idEl) && idEl.TryGetInt64(out var idVal)) id = idVal;
            if (root.TryGetProperty("cmd", out var cmdEl) && cmdEl.ValueKind == JsonValueKind.String) cmd = cmdEl.GetString() ?? string.Empty;
            if (root.TryGetProperty("payload", out var pl)) payload = pl.Clone();
        }
        catch
        {
            return;  // 형식이 깨진 메시지는 무시
        }

        try
        {
            HandleCommand(id, cmd, payload);
        }
        catch (Exception ex)
        {
            RespondError(id, ex.Message);
        }
    }

    private static string GetStr(JsonElement p, string name, string def = "")
    {
        if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty(name, out var el) && el.ValueKind == JsonValueKind.String)
            return el.GetString() ?? def;
        return def;
    }

    private static long GetLong(JsonElement p, string name, long def = 0)
    {
        if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty(name, out var el))
        {
            if (el.ValueKind == JsonValueKind.Number && el.TryGetInt64(out var v)) return v;
            if (el.ValueKind == JsonValueKind.Number && el.TryGetDouble(out var d)) return (long)d;
        }
        return def;
    }

    private static double GetDouble(JsonElement p, string name, double def = 0)
    {
        if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty(name, out var el) && el.ValueKind == JsonValueKind.Number && el.TryGetDouble(out var v)) return v;
        return def;
    }

    private static bool GetBool(JsonElement p, string name, bool def = false)
    {
        if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty(name, out var el))
        {
            if (el.ValueKind == JsonValueKind.True) return true;
            if (el.ValueKind == JsonValueKind.False) return false;
        }
        return def;
    }

    private static string NormalizeVolume(string volume)
    {
        var v = (volume ?? "C:").Trim().TrimEnd('\\', '/').ToUpperInvariant();
        if (v.Length == 1 && v[0] >= 'A' && v[0] <= 'Z') v += ":";
        return v;
    }

    // ───────────────────────────────────────────────────────────────────
    // 명령 처리
    // ───────────────────────────────────────────────────────────────────
    private void HandleCommand(long id, string cmd, JsonElement p)
    {
        switch (cmd)
        {
            case "init":
            {
                var drives = ShellActions.GetDrives();
                var data = JsonSerializer.Serialize(new
                {
                    mode = _scanner != null ? "native" : "demo",
                    @native = _scanner != null,
                    platform = "windows",
                    volumes = drives,
                    rulesLoaded = _mapper?.RuleCount ?? 0,
                    isAdmin = ShellActions.IsAdministrator()
                }, JsonOpts);
                Respond(id, data);
                return;
            }

            case "listVolumes":
                Respond(id, JsonSerializer.Serialize(ShellActions.GetDrives(), JsonOpts));
                return;

            case "scanStart":
            {
                if (_scanner == null) { RespondError(id, "ScannerCore.dll 을 사용할 수 없습니다."); return; }
                if (_dupBusy) { RespondError(id, "중복 탐지가 끝난 뒤 다시 스캔해 주세요."); return; }
                _volume = NormalizeVolume(GetStr(p, "volume", "C:"));
                _appDataMapCacheJson = null;
                var rc = _scanner.ScanStart(_volume, NativeScanner.DS_SCAN_FLAG_ALLOW_MFT, 0);
                if (rc != 0)
                {
                    RespondError(id, "스캔을 시작하지 못했습니다 (code " + rc + ")");
                    return;
                }
                _scanning = true;
                Respond(id, "{\"started\":true,\"mode\":\"native\"}");
                return;
            }

            case "scanCancel":
                _scanner?.ScanCancel();
                Respond(id, "{\"cancelled\":true}");
                return;

            case "getVolumeStats":
                if (_scanner == null) { Respond(id, "null"); return; }
                Respond(id, _scanner.GetVolumeStatsJson());
                return;

            case "getChildren":
            {
                if (_scanner == null) { Respond(id, "null"); return; }
                var parent = (uint)GetLong(p, "parent", 0);
                var offset = (int)GetLong(p, "offset", 0);
                var limit = (int)GetLong(p, "limit", 0);
                var sort = (uint)GetLong(p, "sort", 0);
                Respond(id, _scanner.GetChildrenJson(parent, offset, limit, sort));
                return;
            }

            case "search":
            {
                if (_scanner == null) { Respond(id, "null"); return; }
                var substring = GetStr(p, "substring", string.Empty);
                var extension = GetStr(p, "extension", string.Empty);
                var categoryMask = (uint)GetLong(p, "categoryMask", 0);
                var scope = (uint)GetLong(p, "scope", NativeScanner.DS_NODE_INVALID);
                var flags = (uint)GetLong(p, "flags", NativeScanner.DS_SEARCH_INCLUDE_FILES | NativeScanner.DS_SEARCH_INCLUDE_DIRS);
                var sortMode = (uint)GetLong(p, "sortMode", 0);
                var maxResults = (uint)GetLong(p, "maxResults", 200);
                var offset = (uint)GetLong(p, "offset", 0);
                var minSize = (ulong)Math.Max(0, GetLong(p, "minSize", 0));
                var maxSize = (ulong)Math.Max(0, GetLong(p, "maxSize", 0));
                var maxMtime = (ulong)Math.Max(0, GetLong(p, "maxMtime", 0));
                Respond(id, _scanner.SearchJson(substring, extension, categoryMask, scope, flags, sortMode, maxResults, offset, minSize, maxSize, maxMtime));
                return;
            }

            case "getTreemapSlice":
            {
                if (_scanner == null) { Respond(id, "null"); return; }
                var node = (uint)GetLong(p, "node", 0);
                var depth = (uint)GetLong(p, "depth", 4);
                var maxChildren = (uint)GetLong(p, "maxChildren", 24);
                var minFraction = GetDouble(p, "minFraction", 0.01);
                Respond(id, _scanner.GetTreemapSliceJson(node, depth, maxChildren, minFraction));
                return;
            }

            case "getExtensionStats":
            {
                if (_scanner == null) { Respond(id, "null"); return; }
                Respond(id, _scanner.GetExtensionStatsJson((uint)GetLong(p, "topN", 12)));
                return;
            }

            case "getScanIssues":
            {
                if (_scanner == null) { Respond(id, "{\"total\":0,\"offset\":0,\"items\":[]}"); return; }
                Respond(id, _scanner.GetScanIssuesJson((uint)GetLong(p, "offset", 0), (uint)GetLong(p, "limit", 200)));
                return;
            }

            case "getAgeHistogram":
            {
                if (_scanner == null) { Respond(id, "{\"error\":\"no_scanner\",\"buckets\":[]}"); return; }
                Respond(id, _scanner.GetAgeHistogramJson((uint)GetLong(p, "scope", 0), (ulong)Math.Max(0, GetLong(p, "nowMs", 0))));
                return;
            }

            case "listSnapshots":
                Respond(id, _snapshots.ListJson());
                return;

            case "saveSnapshot":
            {
                if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty("snapshot", out var snapEl) && snapEl.ValueKind == JsonValueKind.Object)
                    Respond(id, _snapshots.SaveJson(snapEl));
                else
                    RespondError(id, "스냅샷 데이터가 없습니다.");
                return;
            }

            case "loadSnapshot":
                Respond(id, _snapshots.LoadJson(GetStr(p, "id", string.Empty)));
                return;

            case "deleteSnapshot":
                Respond(id, _snapshots.DeleteJson(GetStr(p, "id", string.Empty)));
                return;

            case "findDuplicates":
            {
                if (_scanner == null) { RespondError(id, "ScannerCore.dll 을 사용할 수 없습니다."); return; }
                if (_dupBusy) { RespondError(id, "이미 중복 탐지가 진행 중입니다."); return; }
                _dupBusy = true;
                var minSize = Math.Max(0, GetLong(p, "minSize", 1024 * 1024));
                string candidatesJson;
                try
                {
                    candidatesJson = DuplicateFinder.SearchCandidatesJson(_scanner, minSize);
                }
                catch (Exception ex)
                {
                    _dupBusy = false;
                    RespondError(id, "중복 후보를 불러오지 못했습니다: " + ex.Message);
                    return;
                }
                _ = Task.Run(async () =>
                {
                    try
                    {
                        var json = await DuplicateFinder.FindDuplicatesJsonAsync(candidatesJson, minSize).ConfigureAwait(false);
                        Dispatcher.BeginInvoke(new Action(() =>
                        {
                            _dupBusy = false;
                            Respond(id, json);
                        }));
                    }
                    catch (Exception ex)
                    {
                        Dispatcher.BeginInvoke(new Action(() =>
                        {
                            _dupBusy = false;
                            RespondError(id, "중복 탐지 실패: " + ex.Message);
                        }));
                    }
                });
                return;
            }

            case "saveExport":
            {
                var format = GetStr(p, "format", "csv").ToLowerInvariant();
                var content = GetStr(p, "content", string.Empty);
                var isJson = format == "json";
                var suggested = GetStr(p, "fileName", string.Empty);
                if (string.IsNullOrWhiteSpace(suggested))
                    suggested = "DiskScope-export-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + (isJson ? ".json" : ".csv");
                var dlg = new SaveFileDialog
                {
                    Title = isJson ? "JSON로 내보내기" : "CSV로 내보내기",
                    Filter = isJson ? "JSON 파일 (*.json)|*.json" : "CSV 파일 (*.csv)|*.csv",
                    DefaultExt = isJson ? ".json" : ".csv",
                    FileName = suggested,
                    AddExtension = true,
                    OverwritePrompt = true
                };
                if (dlg.ShowDialog(this) != true)
                {
                    Respond(id, "{\"ok\":false,\"canceled\":true}");
                    return;
                }
                try
                {
                    ShellActions.WriteTextFile(dlg.FileName, content);
                    Respond(id, JsonSerializer.Serialize(new { ok = true, format, path = dlg.FileName, size = content.Length }, JsonOpts));
                }
                catch (Exception ex)
                {
                    Respond(id, JsonSerializer.Serialize(new { ok = false, error = ex.Message }, JsonOpts));
                }
                return;
            }

            case "getNodeInfo":
            {
                if (_scanner == null) { Respond(id, "null"); return; }
                Respond(id, _scanner.GetNodeInfoJson((uint)GetLong(p, "node", 0)));
                return;
            }

            case "getNodePath":
            {
                var path = _scanner?.GetNodePath((uint)GetLong(p, "node", 0)) ?? string.Empty;
                Respond(id, JsonSerializer.Serialize(path, JsonOpts));
                return;
            }

            case "getAppDataMap":
            {
                if (_scanner == null || _mapper == null) { Respond(id, "{\"groups\":[]}"); return; }
                if (_appDataMapCacheJson == null)
                {
                    var map = _mapper.Build(_scanner, _volume);
                    _appDataMapCacheJson = JsonSerializer.Serialize(map, JsonOpts);
                }
                Respond(id, _appDataMapCacheJson);
                return;
            }

            case "openInExplorer":
            {
                var path = GetStr(p, "path", string.Empty);
                var select = GetBool(p, "select", false);
                var ok = ShellActions.OpenInExplorer(path, select);
                Respond(id, "{\"ok\":" + (ok ? "true" : "false") + "}");
                return;
            }

            case "copyPath":
            {
                var text = GetStr(p, "text", string.Empty);
                try
                {
                    ShellActions.CopyText(text);
                    Respond(id, "{\"ok\":true}");
                }
                catch (Exception ex)
                {
                    Respond(id, JsonSerializer.Serialize(new { ok = false, error = ex.Message }, JsonOpts));
                }
                return;
            }

            case "moveToRecycleBin":
            {
                var paths = new List<string>();
                if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty("paths", out var arr) && arr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var item in arr.EnumerateArray())
                    {
                        if (item.ValueKind == JsonValueKind.String)
                        {
                            var s = item.GetString();
                            if (!string.IsNullOrWhiteSpace(s)) paths.Add(s!);
                        }
                    }
                }
                var res = ShellActions.MoveToRecycleBin(paths);
                _appDataMapCacheJson = null;  // 다음 조회 때 다시 매핑
                Respond(id, JsonSerializer.Serialize(new { moved = res.Moved, failed = res.Failed, freed = 0 }, JsonOpts));
                return;
            }

            case "exportCsv":
            {
                var rows = new List<CsvExportRow>();
                if (p.ValueKind == JsonValueKind.Object && p.TryGetProperty("rows", out var rowsEl) && rowsEl.ValueKind == JsonValueKind.Array)
                {
                    foreach (var r in rowsEl.EnumerateArray())
                    {
                        if (r.ValueKind != JsonValueKind.Object) continue;
                        rows.Add(new CsvExportRow(
                            GetStr(r, "name", string.Empty),
                            GetStr(r, "path", string.Empty),
                            GetBool(r, "dir", false),
                            GetLong(r, "size", 0),
                            GetLong(r, "alloc", 0),
                            (uint)GetLong(r, "cat", 0),
                            GetStr(r, "safety", string.Empty)));
                    }
                }
                var dlg = new SaveFileDialog
                {
                    Title = "CSV로 내보내기",
                    Filter = "CSV 파일 (*.csv)|*.csv",
                    DefaultExt = ".csv",
                    FileName = "DiskScope-export-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".csv",
                    AddExtension = true,
                    OverwritePrompt = true
                };
                if (dlg.ShowDialog(this) != true)
                {
                    Respond(id, "{\"ok\":false,\"canceled\":true}");
                    return;
                }
                try
                {
                    ShellActions.WriteCsv(dlg.FileName, rows);
                    Respond(id, JsonSerializer.Serialize(new { ok = true, count = rows.Count, path = dlg.FileName }, JsonOpts));
                }
                catch (Exception ex)
                {
                    Respond(id, JsonSerializer.Serialize(new { ok = false, error = ex.Message }, JsonOpts));
                }
                return;
            }

            case "restartAsAdmin":
            {
                var ok = ShellActions.RestartAsAdmin();
                Respond(id, "{\"ok\":" + (ok ? "true" : "false") + "}");
                if (ok)
                {
                    // UAC 승인 후 새 인스턴스가 뜨면 현재 창을 닫는다
                    Dispatcher.BeginInvoke(new Action(() =>
                    {
                        _progressTimer?.Stop();
                        Close();
                    }), DispatcherPriority.Background);
                }
                return;
            }

            default:
                RespondError(id, "알 수 없는 명령: " + cmd);
                return;
        }
    }
}
