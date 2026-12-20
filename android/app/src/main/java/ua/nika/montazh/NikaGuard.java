package ua.nika.montazh;

import android.content.Context;
import android.provider.Settings;

/**
 * Як у Ніці Плейстрім: з увімкненою Нікою (або Нікою SmartKey) програма працює повністю. Без Ніки — з ключем
 * від розробника. Перевіряється системний список увімкнених служб спеціальних можливостей.
 */
final class NikaGuard {
    private NikaGuard() { }

    /** Чи можна зберігати, озвучувати й питати ШІ: Ніка ввімкнена або є ключ. */
    static boolean allowed(Context c) {
        return nikaOn(c) || Activation.active(c);
    }

    /** Чи серед увімкнених служб спеціальних можливостей є Ніка (ua.nika.app) або Ніка SmartKey. */
    static boolean nikaOn(Context c) {
        try {
            if (Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false;
            String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null || s.isEmpty()) return false;
            for (String part : s.split(":")) {
                String p = part.trim().toLowerCase(java.util.Locale.ROOT);
                if (p.startsWith("ua.nika.app/") || p.startsWith("ua.nika.smartkey/") || p.startsWith("ua.nika.smartkey.lite/")) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
