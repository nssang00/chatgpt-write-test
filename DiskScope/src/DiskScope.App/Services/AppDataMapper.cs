// AppDataMapper.cs — AppData 폴더를 실제 응용 프로그램과 연결하는 4단계 전략
//   1) Uninstall 레지스트리 + %LOCALAPPDATA%\Programs + Appx(UWP PackageManager) 설치 목록
//   2) PE FileVersionInfo(ProductName/CompanyName) 보조 매칭
//   3) assets/appdata_rules.json 내장 룰 DB (30+ 앱·개발 캐시, 안전도 safe/caution/data)
//   4) 앱별 합산 + 신뢰도(exact/inferred/unknown) + 고아(Orphan) 폴더 감지 → 코어 트리에 고아 비트 태깅
//
// 크기/노드 인덱스는 C# 이 파일시스템을 다시 훑지 않고, 이미 스캔된 코어 트리에서 경로 조회
// (NativeScanner.LookupPathInfoJson = ds_lookup_path_info) 로 얻는다.
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Json;
using DiskScope.Interop;
using Microsoft.Win32;

namespace DiskScope.Services;

public sealed class AppDataRule
{
    public string Id { get; set; } = string.Empty;
    public string App { get; set; } = string.Empty;
    public string Publisher { get; set; } = string.Empty;
    public string Safety { get; set; } = "caution";
    public string Category { get; set; } = string.Empty;
    public string Note { get; set; } = string.Empty;
    public List<string> Paths { get; set; } = new();
}

public sealed class AppDataRulesFile
{
    public int Version { get; set; } = 1;
    public string Updated { get; set; } = string.Empty;
    public List<AppDataRule> Rules { get; set; } = new();
}

// ---- JS 로 내보내는 결과 모델 (camelCase 직렬화) ----
public sealed class AppDataPathEntry
{
    public string Path { get; set; } = string.Empty;
    public long Size { get; set; }
    public long Alloc { get; set; }
    public string Safety { get; set; } = "caution";
    public string Note { get; set; } = string.Empty;
    public string? RuleId { get; set; }
    public uint? I { get; set; }
    public uint Cat { get; set; }
}

public sealed class AppDataGroup
{
    public string Id { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string Publisher { get; set; } = string.Empty;
    public string Kind { get; set; } = "rule";           // rule | registry | folder | uwp | system | orphan
    public string Confidence { get; set; } = "inferred"; // exact | inferred | unknown
    public bool Orphan { get; set; }
    public string Safety { get; set; } = "caution";
    public long Size { get; set; }
    public long Alloc { get; set; }
    public int FolderCount { get; set; }
    public string Note { get; set; } = string.Empty;
    public string? RuleId { get; set; }
    public List<AppDataPathEntry> Paths { get; set; } = new();
}

public sealed class AppDataMap
{
    public List<AppDataGroup> Groups { get; set; } = new();
    public long GeneratedAt { get; set; }
}

public sealed class AppDataMapper
{
    // 고아 판정에서 제외할 시스템/컨테이너 폴더 (별도 규칙·전용 처리로 이미 다룸)
    private static readonly HashSet<string> IgnoredTopLevel = new(StringComparer.OrdinalIgnoreCase)
    {
        "Microsoft", "Packages", "Programs", "Temp", "CrashDumps", "ConnectedDevicesPlatform",
        "Publishers", "VirtualStore", "History", "IconCache", "Application Data"
    };

    private readonly AppDataRulesFile _rules;
    private readonly string _localAppData;
    private readonly string _roaming;

    public int RuleCount => _rules.Rules.Count;

    private AppDataMapper(AppDataRulesFile rules)
    {
        _rules = rules;
        _localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _roaming = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
    }

    public static AppDataMapper? TryLoad(string rulesPath)
    {
        try
        {
            if (!File.Exists(rulesPath)) return null;
            var opts = new JsonSerializerOptions
            {
                PropertyNameCaseInsensitive = true,
                ReadCommentHandling = JsonCommentHandling.Skip,
                AllowTrailingCommas = true
            };
            var rules = JsonSerializer.Deserialize<AppDataRulesFile>(File.ReadAllText(rulesPath), opts);
            return rules == null ? null : new AppDataMapper(rules);
        }
        catch
        {
            return null;
        }
    }

    // ---- 내부 모델 ----
    private sealed record InstalledApp(string Name, string Publisher, string? Location, string Source);
    private sealed record UwpApp(string PackageName, string DisplayName, string Publisher, string? InstallLocation);
    private sealed record NodeLite(uint Node, long Size, long Alloc, uint Cat);

    /// <summary>스캔 완료된 코어 트리 + 설치 목록을 대조해 AppData 그룹 맵을 만든다.</summary>
    public AppDataMap Build(NativeScanner? scanner, string scannedVolume)
    {
        var map = new AppDataMap { GeneratedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() };
        if (scanner == null) return map;
        if (string.IsNullOrEmpty(_localAppData)) return map;

        // AppData 는 시스템 드라이브에 있으므로, 다른 드라이브를 스캔했으면 빈 맵
        var sysRoot = (Path.GetPathRoot(_localAppData) ?? "C:\\").TrimEnd('\\');
        var vol = (scannedVolume ?? string.Empty).Trim().TrimEnd('\\');
        if (!string.Equals(sysRoot, vol, StringComparison.OrdinalIgnoreCase)) return map;

        var installed = CollectInstalledApps();
        var uwpApps = CollectUwpApps();
        var groups = new Dictionary<string, AppDataGroup>(StringComparer.OrdinalIgnoreCase);
        var matchedPaths = new List<string>();  // 규칙이 실제로 매칭한 경로(소문자)

        // ---- 1) 룰 DB 패턴 확장 + 코어 트리 크기 결합 ----
        foreach (var rule in _rules.Rules)
        {
            if (string.IsNullOrEmpty(rule.Id)) continue;
            foreach (var pattern in rule.Paths)
            {
                foreach (var dir in ExpandPattern(pattern))
                {
                    var full = NormalizeDir(dir);
                    var lower = full.ToLowerInvariant();
                    matchedPaths.Add(lower);
                    if (!TryLookup(scanner, full, out var info)) continue;

                    if (!groups.TryGetValue(rule.Id, out var group))
                    {
                        group = new AppDataGroup
                        {
                            Id = rule.Id,
                            Name = rule.App,
                            Publisher = rule.Publisher,
                            Kind = "rule",
                            Safety = rule.Safety,
                            Note = rule.Note,
                            RuleId = rule.Id,
                            Confidence = "inferred"
                        };
                        groups[rule.Id] = group;
                    }
                    if (group.Paths.Any(p => string.Equals(p.Path, full, StringComparison.OrdinalIgnoreCase))) continue;
                    group.Paths.Add(new AppDataPathEntry
                    {
                        Path = full,
                        Size = info.Size,
                        Alloc = info.Alloc,
                        Safety = rule.Safety,
                        Note = rule.Note,
                        RuleId = rule.Id,
                        I = info.Node,
                        Cat = info.Cat
                    });
                    group.Size += info.Size;
                    group.Alloc += info.Alloc;
                }
            }
        }

        // ---- 2) 규칙 그룹의 신뢰도/종류 보정 (설치 목록·PE 정보와 대조) ----
        var ruleById = _rules.Rules.Where(r => !string.IsNullOrEmpty(r.Id)).GroupBy(r => r.Id).ToDictionary(g => g.Key, g => g.First(), StringComparer.OrdinalIgnoreCase);
        foreach (var g in groups.Values)
        {
            if (g.RuleId != null && ruleById.TryGetValue(g.RuleId, out var rule))
            {
                var match = installed.FirstOrDefault(a => NameMatches(a.Name, a.Publisher, rule.App, rule.Publisher));
                if (match != null)
                {
                    g.Confidence = "exact";
                    g.Kind = string.Equals(match.Source, "folder", StringComparison.OrdinalIgnoreCase) ? "folder" : "registry";
                    if (string.IsNullOrWhiteSpace(g.Publisher) && !string.IsNullOrWhiteSpace(match.Publisher)) g.Publisher = match.Publisher;
                }
            }
            g.FolderCount = g.Paths.Count;
        }

        // ---- 3) %LOCALAPPDATA%\Programs\* (사용자 설치 프로그램) 중 규칙에 없는 폴더 ----
        foreach (var dir in SafeEnumerateDirs(Path.Combine(_localAppData, "Programs")))
        {
            var full = NormalizeDir(dir);
            if (IsPathCovered(full, matchedPaths)) continue;
            if (!TryLookup(scanner, full, out var info)) continue;
            var folderName = Path.GetFileName(full);
            var name = PeProductName(full) ?? folderName;
            var g = new AppDataGroup
            {
                Id = "program-" + folderName.ToLowerInvariant(),
                Name = name,
                Publisher = PeCompanyName(full) ?? string.Empty,
                Kind = "folder",
                Confidence = "exact",
                Safety = "caution",
                Note = "설치된 프로그램(사용자 설치) — 삭제 대신 제거 프로그램 사용 권장"
            };
            g.Paths.Add(new AppDataPathEntry { Path = full, Size = info.Size, Alloc = info.Alloc, Safety = "caution", Note = g.Note, I = info.Node, Cat = info.Cat });
            g.Size = info.Size;
            g.Alloc = info.Alloc;
            g.FolderCount = 1;
            groups[g.Id] = g;
            matchedPaths.Add(full.ToLowerInvariant());
        }

        // ---- 4) UWP/MS Store 패키지 데이터 (%LOCALAPPDATA%\Packages\*) ----
        foreach (var dir in SafeEnumerateDirs(Path.Combine(_localAppData, "Packages")))
        {
            var full = NormalizeDir(dir);
            if (IsPathCovered(full, matchedPaths)) continue;
            if (!TryLookup(scanner, full, out var info)) continue;
            var folderName = Path.GetFileName(full);
            var pkgName = folderName.Split('_')[0];
            var uwp = uwpApps.FirstOrDefault(u => string.Equals(u.PackageName, pkgName, StringComparison.OrdinalIgnoreCase));
            var display = uwp?.DisplayName;
            if (string.IsNullOrWhiteSpace(display) || display.StartsWith("ms-resource:", StringComparison.OrdinalIgnoreCase)) display = pkgName;
            var g = new AppDataGroup
            {
                Id = "uwp-" + folderName.ToLowerInvariant(),
                Name = display!,
                Publisher = uwp?.Publisher ?? string.Empty,
                Kind = "uwp",
                Confidence = uwp != null ? "exact" : "inferred",
                Safety = "caution",
                Note = "MS Store(UWP) 앱 데이터 — 앱 설정 화면에서 초기화 권장"
            };
            g.Paths.Add(new AppDataPathEntry { Path = full, Size = info.Size, Alloc = info.Alloc, Safety = "caution", Note = g.Note, I = info.Node, Cat = info.Cat });
            g.Size = info.Size;
            g.Alloc = info.Alloc;
            g.FolderCount = 1;
            groups[g.Id] = g;
            matchedPaths.Add(full.ToLowerInvariant());
        }

        // ---- 5) 고아(Orphan) 감지: 설치 목록·규칙이 설명하지 못하는 AppData 최상위 폴더 ----
        var orphanNames = new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase);
        foreach (var baseDir in new[] { _localAppData, _roaming })
        {
            foreach (var dir in SafeEnumerateDirs(baseDir))
            {
                var name = Path.GetFileName(dir);
                if (IgnoredTopLevel.Contains(name)) continue;
                var full = NormalizeDir(dir);
                if (IsPathCovered(full, matchedPaths)) continue;
                if (!TryLookup(scanner, full, out var info)) continue;

                var g = new AppDataGroup
                {
                    Id = "orphan-" + name.ToLowerInvariant(),
                    Name = name,
                    Publisher = string.Empty,
                    Kind = "orphan",
                    Confidence = "unknown",
                    Orphan = true,
                    Safety = "caution",
                    Note = "설치 목록·알려진 앱과 일치하지 않는 잔여 폴더 — 삭제 전 내용 확인"
                };
                g.Paths.Add(new AppDataPathEntry { Path = full, Size = info.Size, Alloc = info.Alloc, Safety = "caution", Note = g.Note, I = info.Node, Cat = info.Cat });
                g.Size = info.Size;
                g.Alloc = info.Alloc;
                g.FolderCount = 1;
                groups[g.Id] = g;
                matchedPaths.Add(full.ToLowerInvariant());

                if (!orphanNames.TryGetValue(baseDir, out var lst))
                {
                    lst = new List<string>();
                    orphanNames[baseDir] = lst;
                }
                lst.Add(name);
            }
        }

        // 코어 트리에 고아 비트를 태깅 → 스마트 필터 '고아 AppData' 가 코어 검색(categoryMask)으로 동작
        foreach (var kv in orphanNames)
        {
            try { scanner.TagCategoryByNames(kv.Key, kv.Value, NativeScanner.DS_CAT_ORPHAN_APPDATA); }
            catch { /* 태깅 실패는 치명적이지 않음 */ }
        }

        map.Groups = groups.Values
            .Where(g => g.Paths.Count > 0)
            .OrderBy(g => g.Orphan ? 1 : 0)
            .ThenByDescending(g => g.Size)
            .ThenBy(g => g.Name, StringComparer.OrdinalIgnoreCase)
            .ToList();
        return map;
    }

    // ---- 설치 목록 수집 ----
    private List<InstalledApp> CollectInstalledApps()
    {
        var list = new List<InstalledApp>();
        const string uninstall = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall";
        var hives = new (RegistryHive Hive, RegistryView View)[]
        {
            (RegistryHive.CurrentUser, RegistryView.Registry64),
            (RegistryHive.CurrentUser, RegistryView.Registry32),
            (RegistryHive.LocalMachine, RegistryView.Registry64),
            (RegistryHive.LocalMachine, RegistryView.Registry32)
        };
        foreach (var (hive, view) in hives)
        {
            try
            {
                using var baseKey = RegistryKey.OpenBaseKey(hive, view);
                using var un = baseKey.OpenSubKey(uninstall);
                if (un == null) continue;
                foreach (var sub in un.GetSubKeyNames())
                {
                    try
                    {
                        using var k = un.OpenSubKey(sub);
                        if (k == null) continue;
                        var dn = (k.GetValue("DisplayName") as string)?.Trim();
                        if (string.IsNullOrWhiteSpace(dn)) continue;
                        var pub = (k.GetValue("Publisher") as string)?.Trim() ?? string.Empty;
                        var loc = (k.GetValue("InstallLocation") as string)?.Trim();
                        list.Add(new InstalledApp(dn!, pub, loc, "registry"));
                    }
                    catch { /* 손상된 레지스트리 항목 무시 */ }
                }
            }
            catch { /* 접근 불가 하이브 무시 */ }
        }

        // %LOCALAPPDATA%\Programs\* — 레지스트리에 등록되지 않는 사용자 설치 앱
        try
        {
            foreach (var dir in SafeEnumerateDirs(Path.Combine(_localAppData, "Programs")))
            {
                var nm = PeProductName(dir) ?? Path.GetFileName(dir);
                list.Add(new InstalledApp(nm, PeCompanyName(dir) ?? string.Empty, dir, "folder"));
            }
        }
        catch { }

        return list;
    }

    private List<UwpApp> CollectUwpApps()
    {
        var list = new List<UwpApp>();
        try
        {
            var pm = new Windows.Management.Deployment.PackageManager();
            foreach (var pkg in pm.FindPackagesForUser(string.Empty))
            {
                try
                {
                    var id = pkg.Id;
                    var name = pkg.DisplayName;
                    if (string.IsNullOrWhiteSpace(name) || name.StartsWith("ms-resource:", StringComparison.OrdinalIgnoreCase)) name = id.Name;
                    var pub = pkg.PublisherDisplayName ?? string.Empty;
                    list.Add(new UwpApp(id.Name, name!, pub, pkg.InstalledLocation?.Path));
                }
                catch { /* 개별 패키지 메타 오류 무시 */ }
            }
        }
        catch
        {
            // WinRT PackageManager 를 쓸 수 없는 환경(서버 코어 등)에서는 UWP 매칭 생략
        }
        return list;
    }

    // ---- PE 버전 정보 (보조 매칭) ----
    private static string? PeProductName(string dir) => PeVersionString(dir, vi => vi.ProductName);
    private static string? PeCompanyName(string dir) => PeVersionString(dir, vi => vi.CompanyName);

    private static string? PeVersionString(string dir, Func<FileVersionInfo, string?> selector)
    {
        try
        {
            if (!Directory.Exists(dir)) return null;
            var count = 0;
            foreach (var exe in Directory.EnumerateFiles(dir, "*.exe", SearchOption.TopDirectoryOnly))
            {
                if (++count > 6) break;
                try
                {
                    var v = selector(FileVersionInfo.GetVersionInfo(exe))?.Trim();
                    if (!string.IsNullOrWhiteSpace(v)) return v;
                }
                catch { }
            }
        }
        catch { }
        return null;
    }

    // ---- 경로 패턴 확장 ('*' = 한 세그먼트) ----
    private static IEnumerable<string> ExpandPattern(string pattern)
    {
        string expanded;
        try { expanded = Environment.ExpandEnvironmentVariables(pattern ?? string.Empty); }
        catch { yield break; }
        if (string.IsNullOrWhiteSpace(expanded) || expanded.IndexOf('%') >= 0) yield break;  // 미정의 환경변수
        var parts = expanded.Split(new[] { '\\', '/' }, StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length < 2) yield break;
        if (parts[0].Length != 2 || parts[0][1] != ':') yield break;  // 드라이브 절대경로만 지원

        var results = new List<string>();
        Walk(parts[0] + "\\", parts, 1, 0, results);
        foreach (var r in results) yield return r;
    }

    private static void Walk(string current, string[] segs, int idx, int depth, List<string> outList)
    {
        if (depth > 24 || outList.Count > 4000) return;
        if (idx >= segs.Length)
        {
            try
            {
                if (!Directory.Exists(current)) return;
                var trimmed = current.TrimEnd('\\');
                if (trimmed.Length == 2 && trimmed[1] == ':') trimmed += "\\";
                outList.Add(trimmed);
            }
            catch { }
            return;
        }
        var seg = segs[idx];
        if (seg == "*")
        {
            foreach (var d in SafeEnumerateDirs(current)) Walk(d, segs, idx + 1, depth + 1, outList);
        }
        else
        {
            Walk(Path.Combine(current, seg), segs, idx + 1, depth + 1, outList);
        }
    }

    private static IEnumerable<string> SafeEnumerateDirs(string dir)
    {
        if (string.IsNullOrEmpty(dir)) yield break;
        string[] arr;
        try
        {
            if (!Directory.Exists(dir)) yield break;
            arr = Directory.GetDirectories(dir);
        }
        catch
        {
            yield break;
        }
        foreach (var d in arr) yield return d;
    }

    private static string NormalizeDir(string path)
    {
        try { return Path.GetFullPath(path).TrimEnd('\\'); }
        catch { return path.TrimEnd('\\'); }
    }

    private static bool IsPathCovered(string fullPath, List<string> matchedLower)
    {
        var lower = fullPath.ToLowerInvariant();
        var prefix = lower + "\\";
        foreach (var m in matchedLower)
        {
            if (m == lower || m.StartsWith(prefix, StringComparison.Ordinal)) return true;
        }
        return false;
    }

    private static bool TryLookup(NativeScanner scanner, string path, out NodeLite info)
    {
        info = new NodeLite(0, 0, 0, 0);
        try
        {
            var json = scanner.LookupPathInfoJson(path);
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object) return false;
            if (!root.TryGetProperty("found", out var found) || found.ValueKind != JsonValueKind.True) return false;
            var node = root.TryGetProperty("i", out var iEl) && iEl.TryGetUInt32(out var iv) ? iv : 0u;
            var size = root.TryGetProperty("size", out var sEl) && sEl.TryGetInt64(out var sv) ? sv : 0L;
            var alloc = root.TryGetProperty("alloc", out var aEl) && aEl.TryGetInt64(out var av) ? av : 0L;
            var cat = root.TryGetProperty("cat", out var cEl) && cEl.TryGetUInt32(out var cv) ? cv : 0u;
            info = new NodeLite(node, size, alloc, cat);
            return true;
        }
        catch
        {
            return false;
        }
    }

    // ---- 이름 매칭 (설치 목록 vs 룰) ----
    private static string NormalizeName(string? s)
    {
        if (string.IsNullOrEmpty(s)) return string.Empty;
        var sb = new StringBuilder(s.Length);
        foreach (var ch in s)
        {
            if (!char.IsWhiteSpace(ch)) sb.Append(char.ToLowerInvariant(ch));
        }
        return sb.ToString();
    }

    private static bool NameMatches(string installedName, string installedPublisher, string ruleApp, string rulePublisher)
    {
        var a = NormalizeName(installedName);
        var b = NormalizeName(ruleApp);
        if (a.Length == 0 || b.Length == 0) return false;
        if (a.Contains(b, StringComparison.Ordinal) || b.Contains(a, StringComparison.Ordinal)) return true;

        // 퍼블리셔가 같고 앱 이름의 첫 단어(제조사/제품군)가 겹치면 정확 매칭으로 인정
        var aPub = NormalizeName(installedPublisher);
        var bPub = NormalizeName(rulePublisher);
        if (aPub.Length >= 3 && bPub.Length >= 3 && (aPub.Contains(bPub, StringComparison.Ordinal) || bPub.Contains(aPub, StringComparison.Ordinal)))
        {
            var bw = ruleApp.Split(' ', StringSplitOptions.RemoveEmptyEntries).FirstOrDefault() ?? string.Empty;
            var aw = installedName.Split(' ', StringSplitOptions.RemoveEmptyEntries).FirstOrDefault() ?? string.Empty;
            if (bw.Length >= 4 && NormalizeName(aw).Contains(NormalizeName(bw), StringComparison.Ordinal)) return true;
        }
        return false;
    }
}
