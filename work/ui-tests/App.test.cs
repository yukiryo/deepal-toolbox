using Microsoft.UI.Xaml;

namespace Deepal.Toolbox.App;

// Only the copied test project uses this startup class. The production App.xaml is unchanged.
public partial class App : Application
{
    public static MainWindow? MainWindow { get; private set; }
    private readonly RegressionHost host;

    public App()
    {
        host = new RegressionHost();
        UnhandledException += (_, args) =>
        {
            host.RecordUnhandledException(args.Exception);
            args.Handled = true;
        };
        host.Note("App constructor before resources");
        InitializeComponent();
        host.Note("App constructor after resources");
    }

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            host.Note("OnLaunched before MainWindow constructor");
            MainWindow = new MainWindow();
            host.Note("OnLaunched after MainWindow constructor");
            await host.RunAsync(MainWindow);
        }
        catch (Exception exception) { host.FailStartup(exception); }
    }
}
