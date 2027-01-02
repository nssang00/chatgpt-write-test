// SnapshotStore.cs — DiskScope 경량 스냅샷 저장소
//   위치: %LocalAppData%\DiskScope\snapshots\{id}.json
//   - 목록/저장/불러오기/삭제를 JSON 문자열로 돌려준다 (JS 브리지로 그대로 전달).
//   - id 는 [A-Za-z0-9_-] 만 허용해 경로 탈출을 막는다.
using System.IO;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace DiskScope.Services;

public sealed class SnapshotStore
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    private readonly string _dir;

    public SnapshotStore()
    {
        _dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DiskScope", "snapshots");
    }

    public string DirectoryPath => _dir;

    private static bool IsSafeId(string? id)
    {
        if (string.IsNullOrEmpty(id) || id.Length > 80) return false;
        foreach (var c in id)
        {
            if (!(char.IsLetterOrDigit(c) || c == '-' || c == '_')) return false;
        }
        return true;
    }

    private string PathFor(string id) => Path.Combine(_dir, id + ".json");

    private static string? Str(JsonElement el, string name)
    {
        if (el.ValueKind == JsonValueKind.Object && el.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String)
            return v.GetString();
        return null;
    }

    private static long Num(JsonElement el, string name)
    {
        if (el.ValueKind == JsonValueKind.Object && el.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number)
        {
            if (v.TryGetInt64(out var l)) return l;
            if (v.TryGetDouble(out var d)) return (long)d;
        }
        return 0;
    }

    private sealed class SnapMeta
    {
        public string Id { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Volume { get; set; } = "C:";
        public long TakenAt { get; set; }
        public bool Sample { get; set; }
        public long TotalLogical { get; set; }
        public long TotalAlloc { get; set; }
        public long Files { get; set; }
        public long Dirs { get; set; }
        public int EntryCount { get; set; }
    }

    /// <summary>저장된 스냅샷 메타 목록: {"items":[{id,name,volume,takenAt,sample,totalLogical,totalAlloc,files,dirs,entryCount}], "storage":"localAppData"}</summary>
    public string ListJson()
    {
        var items = new List<SnapMeta>();
        try
        {
            if (Directory.Exists(_dir))
            {
                foreach (var file in Directory.EnumerateFiles(_dir, "*.json"))
                {
                    try
                    {
                        var id = Path.GetFileNameWithoutExtension(file);
                        if (!IsSafeId(id)) continue;
                        using var doc = JsonDocument.Parse(File.ReadAllText(file, Utf8NoBom));
                        var root = doc.RootElement;
                        if (root.ValueKind != JsonValueKind.Object) continue;
                        var entryCount = 0;
                        if (root.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
                            entryCount = entries.GetArrayLength();
                        items.Add(new SnapMeta
                        {
                            Id = id,
                            Name = Str(root, "name") ?? id,
                            Volume = Str(root, "volume") ?? "C:",
                            TakenAt = Num(root, "takenAt"),
                            Sample = false,
                            TotalLogical = Num(root, "totalLogical"),
                            TotalAlloc = Num(root, "totalAlloc"),
                            Files = Num(root, "files"),
                            Dirs = Num(root, "dirs"),
                            EntryCount = entryCount
                        });
                    }
                    catch
                    {
                        // 손상된 파일 하나는 건너뛴다
                    }
                }
            }
        }
        catch
        {
            // 디렉터리 접근 실패 → 빈 목록
        }
        items.Sort((a, b) => b.TakenAt.CompareTo(a.TakenAt));
        return JsonSerializer.Serialize(new { items, storage = "localAppData" }, JsonOpts);
    }

    /// <summary>스냅샷 JSON 을 저장한다. 반환: {"ok":true,"id":...,"name":...,"takenAt":...,"entryCount":N,"path":...}</summary>
    public string SaveJson(JsonElement snapshot)
    {
        if (snapshot.ValueKind != JsonValueKind.Object)
            return JsonSerializer.Serialize(new { ok = false, error = "invalid_snapshot" }, JsonOpts);
        try
        {
            Directory.CreateDirectory(_dir);
            var requestedId = Str(snapshot, "id") ?? string.Empty;
            var id = IsSafeId(requestedId) ? requestedId : ("snap-" + DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            var node = JsonNode.Parse(snapshot.GetRawText()) as JsonObject;
            if (node == null) return JsonSerializer.Serialize(new { ok = false, error = "invalid_snapshot" }, JsonOpts);
            node["id"] = id;
            if (node["takenAt"] == null || Num(snapshot, "takenAt") <= 0)
                node["takenAt"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (node["sample"] == null) node["sample"] = false;
            var json = node.ToJsonString(JsonOpts);
            var path = PathFor(id);
            File.WriteAllText(path, json, Utf8NoBom);
            var entryCount = 0;
            if (snapshot.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
                entryCount = entries.GetArrayLength();
            return JsonSerializer.Serialize(new
            {
                ok = true,
                id,
                name = Str(snapshot, "name") ?? id,
                takenAt = Num(snapshot, "takenAt") > 0 ? Num(snapshot, "takenAt") : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                entryCount,
                path
            }, JsonOpts);
        }
        catch (Exception ex)
        {
            return JsonSerializer.Serialize(new { ok = false, error = ex.Message }, JsonOpts);
        }
    }

    /// <summary>저장된 스냅샷 JSON 원문을 돌려준다. 없으면 "null".</summary>
    public string LoadJson(string id)
    {
        try
        {
            if (!IsSafeId(id)) return "null";
            var path = PathFor(id);
            if (!File.Exists(path)) return "null";
            var text = File.ReadAllText(path, Utf8NoBom);
            return string.IsNullOrWhiteSpace(text) ? "null" : text;
        }
        catch
        {
            return "null";
        }
    }

    /// <summary>스냅샷 삭제: {"ok":true,"id":...,"remaining":N} 또는 {"ok":false,"error":"not_found"}</summary>
    public string DeleteJson(string id)
    {
        try
        {
            if (!IsSafeId(id)) return JsonSerializer.Serialize(new { ok = false, error = "invalid_id" }, JsonOpts);
            var path = PathFor(id);
            if (!File.Exists(path)) return JsonSerializer.Serialize(new { ok = false, error = "not_found" }, JsonOpts);
            File.Delete(path);
            var remaining = Directory.Exists(_dir) ? Directory.GetFiles(_dir, "*.json").Length : 0;
            return JsonSerializer.Serialize(new { ok = true, id, remaining }, JsonOpts);
        }
        catch (Exception ex)
        {
            return JsonSerializer.Serialize(new { ok = false, error = ex.Message }, JsonOpts);
        }
    }
}
