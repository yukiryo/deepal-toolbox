using Microsoft.UI.Xaml.Controls;
using Windows.System;

namespace Deepal.Toolbox.App.Pages;

public sealed partial class AboutPage : Page
{
    public AboutPage()
    {
        InitializeComponent();
        DataPathLabel.Text = "签名数据：" + Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DeepalToolbox", "signing");
    }

    private async void AuthorAvatarButton_Click(object sender, Microsoft.UI.Xaml.RoutedEventArgs e)
    {
        await Launcher.LaunchUriAsync(new Uri("https://github.com/yukiryo"));
    }
}
