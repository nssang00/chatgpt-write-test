using System.Windows;
using System.Windows.Threading;

namespace DiskScope;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        // 처리되지 않은 예외로 앱이 조용히 죽지 않게 한다 (로그를 남기고 계속)
        DispatcherUnhandledException += OnDispatcherUnhandledException;
        AppDomain.CurrentDomain.UnhandledException += (_, args) =>
        {
            TryWriteCrashLog(args.ExceptionObject as Exception);
        };
    }

    private void OnDispatcherUnhandledException(object sender, DispatcherUnhandledExceptionEventArgs e)
    {
        TryWriteCrashLog(e.Exception);
        e.Handled = true;
    }

    private static void TryWriteCrashLog(Exception? ex)
    {
        if (ex == null) return;
        try
        {
            var dir = System.IO.Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DiskScope", "logs");
            System.IO.Directory.CreateDirectory(dir);
            var file = System.IO.Path.Combine(dir, "crash-" + DateTime.Now.ToString("yyyyMMdd") + ".log");
            System.IO.File.AppendAllText(file, "[" + DateTime.Now.ToString("O") + "] " + ex + Environment.NewLine);
        }
        catch
        {
            // 로그 실패는 무시
        }
    }
}
