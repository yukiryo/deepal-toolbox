using System.Text.Json;

namespace Deepal.Toolbox.Android.Modules;

internal static class BootAutoScalePreference
{
    public static bool IsRequested(bool enabled, string? rulesJson, string? legacyPackage)
    {
        if (!enabled) return false;
        if (rulesJson is not null)
        {
            try
            {
                using var document = JsonDocument.Parse(rulesJson);
                return document.RootElement.ValueKind == JsonValueKind.Array
                    && document.RootElement.GetArrayLength() > 0;
            }
            catch (JsonException)
            {
                // A saved but damaged list still needs recovery so the real
                // auto-scale state can show its configuration error.
                return !string.IsNullOrWhiteSpace(rulesJson);
            }
        }
        return !string.IsNullOrWhiteSpace(legacyPackage);
    }
}
