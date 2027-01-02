// DuplicateFinder.cs — 초고속 중복 파일 탐지 (2단계)
//   1단계: C++ 스캔 결과(ScannerCore)에서 minSize 이상 파일을 크기별로 그룹화 (동일 크기 후보만)
//   2단계: 앞 64KB + 뒤 64KB 만 읽어 SHA-256 부분 해시 → 같은 (크기, 해시) 그룹이 중복
//   * SearchCandidatesJson 은 ScannerCore 트리를 읽으므로 UI 스레드에서 호출하고,
//     해싱(실제 파일 I/O)은 FindDuplicatesJsonAsync 의 Task.Run 안에서 병렬로 수행한다.
using System.Collections.Concurrent;
using System.IO;
using System.Security.Cryptography;
using System.Text.Encodings.Web;
using System.Text.Json;
using DiskScope.Interop;

namespace DiskScope.Services;

public static class DuplicateFinder
{
    private const int ChunkSize = 64 * 1024;
    private const int MaxCandidateFiles = 20000;

    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    private sealed class DupFile
    {
        public string Path { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public long Size { get; set; }
        public long Alloc { get; set; }
        public long Mtime { get; set; }
        public uint Flags { get; set; }
    }

    private sealed class DupGroup
    {
        public long Size { get; set; }
        public string Hash { get; set; } = string.Empty;
        public long Wasted { get; set; }
        public List<DupFile> Files { get; set; } = new();
    }

    private sealed class DupResult
    {
        public long MinSize { get; set; }
        public int ScannedFiles { get; set; }
        public int CandidateFiles { get; set; }
        public int GroupCount { get; set; }
        public long TotalWasted { get; set; }
        public List<DupGroup> Groups { get; set; } = new();
    }

    /// <summary>UI 스레드에서 호출: ScannerCore 트리에서 minSize 이상 파일을 크기순으로 최대 2만 개 가져온다.</summary>
    public static string SearchCandidatesJson(NativeScanner scanner, long minSize)
    {
        if (minSize < 0) minSize = 0;
        try
        {
            return scanner.SearchJson(
                substring: string.Empty,
                extension: string.Empty,
                categoryMask: 0,
                scope: NativeScanner.DS_NODE_INVALID,
                flags: NativeScanner.DS_SEARCH_INCLUDE_FILES | NativeScanner.DS_SEARCH_INCLUDE_PATH,
                sortMode: 0, // DS_SORT_SIZE_DESC
                maxResults: MaxCandidateFiles,
                offset: 0,
                minSize: (ulong)minSize,
                maxSize: 0);
        }
        catch
        {
            return "null";
        }
    }

    /// <summary>후보 검색 JSON 을 받아 실제 파일 부분 해시(2단계)로 중복 그룹을 만든다. 결과는 camelCase JSON.</summary>
    public static async Task<string> FindDuplicatesJsonAsync(string searchJson, long minSize, CancellationToken ct = default)
    {
        var files = ParseSearchItems(searchJson);
        var sizeGroups = files
            .GroupBy(f => f.Size)
            .Where(g => g.Count() > 1)
            .ToList();
        var candidates = sizeGroups.SelectMany(g => g).ToList();

        // 2단계: 부분 해시 (앞 64KB + 뒤 64KB SHA-256), 파일 I/O 는 백그라운드 병렬 처리
        var hashes = new ConcurrentDictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        await Task.Run(() =>
        {
            var options = new ParallelOptions
            {
                MaxDegreeOfParallelism = Math.Max(2, Math.Min(8, Environment.ProcessorCount)),
                CancellationToken = ct
            };
            Parallel.ForEach(candidates, options, f =>
            {
                ct.ThrowIfCancellationRequested();
                var h = PartialHash(f.Path, f.Size);
                if (h != null) hashes[f.Path] = h;
            });
        }, ct).ConfigureAwait(false);

        var groups = new List<DupGroup>();
        long totalWasted = 0;
        foreach (var sg in sizeGroups)
        {
            var byHash = sg
                .Select(f => new { File = f, Hash = hashes.TryGetValue(f.Path, out var h) ? h : null })
                .Where(x => x.Hash != null)
                .GroupBy(x => x.Hash!)
                .Where(g => g.Count() > 1);
            foreach (var hg in byHash)
            {
                var list = hg.Select(x => x.File)
                    .OrderBy(f => f.Path, StringComparer.OrdinalIgnoreCase)
                    .ToList();
                var wasted = list[0].Size * (list.Count - 1);
                totalWasted += wasted;
                groups.Add(new DupGroup
                {
                    Size = list[0].Size,
                    Hash = hg.Key.ToLowerInvariant(),
                    Wasted = wasted,
                    Files = list
                });
            }
        }
        groups.Sort((a, b) =>
        {
            var c = b.Wasted.CompareTo(a.Wasted);
            return c != 0 ? c : b.Size.CompareTo(a.Size);
        });

        var result = new DupResult
        {
            MinSize = minSize,
            ScannedFiles = files.Count,
            CandidateFiles = candidates.Count,
            GroupCount = groups.Count,
            TotalWasted = totalWasted,
            Groups = groups
        };
        return JsonSerializer.Serialize(result, JsonOpts);
    }

    private static string? PartialHash(string path, long size)
    {
        try
        {
            using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, ChunkSize, FileOptions.RandomAccess);
            using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            var buf = new byte[ChunkSize];
            var n = fs.Read(buf, 0, buf.Length);
            if (n > 0) sha.AppendData(buf, 0, n);
            if (size > ChunkSize)
            {
                var tailStart = Math.Max(0, size - ChunkSize);
                fs.Seek(tailStart, SeekOrigin.Begin);
                var m = fs.Read(buf, 0, buf.Length);
                if (m > 0) sha.AppendData(buf, 0, m);
            }
            return Convert.ToHexString(sha.GetHashAndReset());
        }
        catch
        {
            return null;  // 접근 불가/사라진 파일은 후보에서 제외
        }
    }

    private static List<DupFile> ParseSearchItems(string json)
    {
        var list = new List<DupFile>();
        if (string.IsNullOrWhiteSpace(json)) return list;
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.ValueKind != JsonValueKind.Object) return list;
            if (!doc.RootElement.TryGetProperty("items", out var items) || items.ValueKind != JsonValueKind.Array) return list;
            foreach (var it in items.EnumerateArray())
            {
                if (it.ValueKind != JsonValueKind.Object) continue;
                if (it.TryGetProperty("dir", out var dirEl) && dirEl.ValueKind == JsonValueKind.True) continue;
                var path = it.TryGetProperty("path", out var pEl) && pEl.ValueKind == JsonValueKind.String ? (pEl.GetString() ?? string.Empty) : string.Empty;
                if (path.Length == 0) continue;
                var name = it.TryGetProperty("name", out var nEl) && nEl.ValueKind == JsonValueKind.String ? (nEl.GetString() ?? string.Empty) : Path.GetFileName(path);
                long size = it.TryGetProperty("size", out var sEl) && sEl.ValueKind == JsonValueKind.Number && sEl.TryGetInt64(out var sz) ? sz : 0;
                long alloc = it.TryGetProperty("alloc", out var aEl) && aEl.ValueKind == JsonValueKind.Number && aEl.TryGetInt64(out var al) ? al : 0;
                long mtime = it.TryGetProperty("mtime", out var mEl) && mEl.ValueKind == JsonValueKind.Number && mEl.TryGetInt64(out var mt) ? mt : 0;
                uint flags = it.TryGetProperty("flags", out var fEl) && fEl.ValueKind == JsonValueKind.Number && fEl.TryGetUInt32(out var fl) ? fl : 0;
                if (size <= 0) continue;
                list.Add(new DupFile { Path = path, Name = name, Size = size, Alloc = alloc, Mtime = mtime, Flags = flags });
            }
        }
        catch
        {
            // 형식 오류 → 빈 후보
        }
        return list;
    }
}
