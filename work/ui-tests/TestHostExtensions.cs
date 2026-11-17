using Deepal.Toolbox.App.Modules.SplitApk;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App
{
    public sealed partial class MainWindow
    {
        internal Grid TestRoot => RootGrid;
        internal bool TestCloseDialogOpen => closeDialogOpen;
        internal void TestSetBusy(bool value) => SetBusy(value);
        internal void TestSetPage(SplitApkPage page) => PageHost.Content = page;
    }
}

namespace Deepal.Toolbox.App.Modules.SplitApk
{
    public sealed partial class SplitApkPage
    {
        internal Task TestSelectAsync(string path) => SelectAsync(path);
        internal void TestBuildExistingOutput(string path)
        {
            OutputPathBox.Text = path;
            BuildButton_Click(BuildButton, new RoutedEventArgs());
        }
        internal bool TestBusy => busy;
        internal string? TestSelectedPackage => selected?.PackageName;
        internal string? TestSelectedPath => selected?.FilePath;
        internal bool TestBuildEnabled => BuildButton.IsEnabled;
        internal InfoBar TestStatus => StatusBar;
        internal Visibility TestProgressVisibility => ProgressPanel.Visibility;
        internal Visibility TestResultVisibility => ResultCard.Visibility;
    }
}
