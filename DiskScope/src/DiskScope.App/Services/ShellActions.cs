// ShellActions.cs — 탐색기 열기 / 클립보드 / 휴지통 이동 / CSV 내보내기 / 드라이브 목록 / 관리자 재실행
using System.Diagnostics;
using System.IO;
using System.Security.Principal;
using System.Text;
using System.Windows;
using Microsoft.VisualBasic.FileIO;

namespace DiskScope.Services;

public sealed record DriveInfoLite(string Root, string Name, string Label, string Fs, long Total, long Free, bool Fixed);

public sealed record CsvExportRow(string Name, string Path, bool Dir, long Size, long Alloc, uint Cat, string Safety);

public sealed record RecycleResult(int Moved, List<string> Failed);

public static class ShellActions
{
    public static bool IsAdministrator()
    {
        try
        {
            using var identity = WindowsIdentity.GetCurrent();
            var principal = new WindowsPrincipal(identity);
            return principal.IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>고정/이동식 드라이브 목록 (C# 쪽 목록. 네이티브 ds_list_volumes 와 같은 모양).</summary>
    public static List<DriveInfoLite> GetDrives()
    {
        var list = new List<DriveInfoLite>();
        try
        {
            foreach (var d in DriveInfo.GetDrives())
            {
                try
                {
                    if (d.DriveType != DriveType.Fixed && d.DriveType != DriveType.Removable) continue;
                    if (!d.IsReady) continue;
                    var name = d.Name.TrimEnd('\\');
                    var label = string.Empty;
                    var fs = string.Empty;
                    try { label = d.VolumeLabel ?? string.Empty; } catch { /* 권한 없음 */ }
                    try { fs = d.DriveFormat ?? string.Empty; } catch { /* 권한 없음 */ }
                    list.Add(new DriveInfoLite(d.RootDirectory.FullName, name, label, fs, d.TotalSize, d.AvailableFreeSpace, d.DriveType == DriveType.Fixed));
                }
                catch
                {
                    // 개별 드라이브 오류는 무시
                }
            }
        }
        catch
        {
            // 드라이브 열거 실패 시 빈 목록
        }
        list.Sort((a, b) => string.CompareOrdinal(a.Name, b.Name));
        return list;
    }

    /// <summary>탐색기에서 폴더를 열거나(select=false) 파일/폴더를 선택 상태로 연다(select=true → /select,).</summary>
    public static bool OpenInExplorer(string path, bool select)
    {
        if (string.IsNullOrWhiteSpace(path)) return false;
        try
        {
            var psi = new ProcessStartInfo("explorer.exe") { UseShellExecute = true };
            if (select)
            {
                // 파일이면 그 파일을, 폴더면 그 폴더를 부모 창에서 선택한다
                psi.Arguments = "/select,\"" + path + "\"";
            }
            else
            {
                psi.Arguments = "\"" + path + "\"";
            }
            Process.Start(psi);
            return true;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>클립보드에 UTF-8 텍스트 복사 (UI 스레드에서 호출).</summary>
    public static void CopyText(string text)
    {
        for (var attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                Clipboard.SetText(text ?? string.Empty);
                return;
            }
            catch (Exception)
            {
                // 다른 프로세스가 클립보드를 점유 중일 수 있음 → 잠시 대기 후 재시도
                Thread.Sleep(40);
            }
        }
        throw new InvalidOperationException("클립보드를 사용할 수 없습니다.");
    }

    /// <summary>선택한 파일/폴더를 휴지통으로 이동한다 (복구 가능). 실패한 경로는 Failed 에 담아 돌려준다.</summary>
    public static RecycleResult MoveToRecycleBin(IEnumerable<string> paths)
    {
        var moved = 0;
        var failed = new List<string>();
        foreach (var path in paths)
        {
            if (string.IsNullOrWhiteSpace(path)) continue;
            try
            {
                if (Directory.Exists(path))
                {
                    FileSystem.DeleteDirectory(path, UIOption.OnlyErrorDialogs, RecycleOption.SendToRecycleBin, UICancelOption.DoNothing);
                    moved++;
                }
                else if (File.Exists(path))
                {
                    FileSystem.DeleteFile(path, UIOption.OnlyErrorDialogs, RecycleOption.SendToRecycleBin, UICancelOption.DoNothing);
                    moved++;
                }
                else
                {
                    failed.Add(path);
                }
            }
            catch
            {
                failed.Add(path);
            }
        }
        return new RecycleResult(moved, failed);
    }

    /// <summary>선택 항목을 UTF-8(BOM) CSV 로 저장한다. 엑셀에서 한글이 깨지지 않도록 BOM 포함.</summary>
    public static void WriteCsv(string filePath, IEnumerable<CsvExportRow> rows, CancellationToken ct = default)
    {
        var sb = new StringBuilder();
        sb.AppendLine("name,path,type,size_bytes,alloc_bytes,category_bits,safety");
        foreach (var r in rows)
        {
            ct.ThrowIfCancellationRequested();
            sb.Append(Csv(r.Name)).Append(',')
              .Append(Csv(r.Path)).Append(',')
              .Append(r.Dir ? "folder" : "file").Append(',')
              .Append(r.Size).Append(',')
              .Append(r.Alloc).Append(',')
              .Append(r.Cat).Append(',')
              .Append(Csv(r.Safety)).AppendLine();
        }
        File.WriteAllText(filePath, sb.ToString(), new UTF8Encoding(encoderShouldEmitUTF8Identifier: true));
    }

    /// <summary>텍스트(CSV/JSON 등)를 UTF-8(BOM 없음)로 저장한다. CSV 문자열 자체에 \uFEFF 가 포함되어 있으면 그대로 보존된다.</summary>
    public static void WriteTextFile(string filePath, string content)
    {
        File.WriteAllText(filePath, content ?? string.Empty, new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
    }

    private static string Csv(string? value)
    {
        var v = value ?? string.Empty;
        return "\"" + v.Replace("\"", "\"\"") + "\"";
    }

    /// <summary>현재 실행 파일을 UAC 상승(runas)으로 다시 실행한다. 성공 시 호출측은 기존 창을 닫는다.</summary>
    public static bool RestartAsAdmin()
    {
        var exe = Environment.ProcessPath;
        if (string.IsNullOrEmpty(exe)) return false;
        try
        {
            var psi = new ProcessStartInfo(exe)
            {
                UseShellExecute = true,
                Verb = "runas",
                Arguments = "--elevated"
            };
            Process.Start(psi);
            return true;
        }
        catch
        {
            // 사용자가 UAC 를 거부한 경우 포함
            return false;
        }
    }
}
