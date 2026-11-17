using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App.Pages;

public sealed partial class AboutPage : Page
{
    public AboutPage()
    {
        InitializeComponent();
        DataPathLabel.Text = "签名数据：" + Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DeepalToolbox", "signing");
    }
}
