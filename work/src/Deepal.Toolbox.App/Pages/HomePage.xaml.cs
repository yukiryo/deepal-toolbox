using Deepal.Toolbox.App.Modules;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App.Pages;

public sealed partial class HomePage : Page
{
    private readonly Action<string> navigate;

    public HomePage(ToolRegistry registry, Action<string> navigate)
    {
        InitializeComponent();
        this.navigate = navigate;
        ToolsRepeater.ItemsSource = registry.Tools;
    }

    private void ToolCard_Click(object sender, RoutedEventArgs args)
    {
        if (sender is Button { Tag: string id }) navigate(id);
    }
}
