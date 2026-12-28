package io.github.abdurazaaqmohammed.feature.apk.translate;

import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.container.SpecTypePair;
import com.reandroid.arsc.item.TableString;
import com.reandroid.arsc.pool.TableStringPool;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValue;
import com.reandroid.arsc.value.ValueType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Selects the string pool texts of the default configuration. The translation
 * replaces these texts in the pool, so it shows in each device language that has
 * no own translation. The selection rules are those of APK Translator AI.
 */
public final class PoolStrings {

    private static final Pattern MARKUP = Pattern.compile("<[a-zA-Z/][^<>]{0,25}>");
    private static final Pattern FORMAT = Pattern.compile("%\\d*\\$?[sdfSDF]");

    private PoolStrings() {
    }

    /** Returns the texts to translate. The key is the index in the string pool. */
    public static Map<Integer, String> collect(TableBlock table) {
        Set<Integer> indexes = new TreeSet<>();
        for (PackageBlock pkg : table.listPackages()) {
            for (SpecTypePair spec : pkg.listSpecTypePairs()) {
                if (!"string".equals(spec.getTypeName())) continue;
                for (TypeBlock block : (Iterable<TypeBlock>) spec::getTypeBlocks) {
                    String locale = block.getResConfig().getLocale();
                    if (locale != null && !locale.isEmpty()) continue;
                    for (Entry entry : block.listEntries(true)) {
                        if (entry == null || entry.isNull()) continue;
                        ResValue value = entry.getResValue();
                        if (value != null && value.getValueType() == ValueType.STRING) {
                            indexes.add(value.getData());
                        }
                    }
                }
            }
        }
        Map<Integer, String> texts = new LinkedHashMap<>();
        TableStringPool pool = table.getTableStringPool();
        for (int index : indexes) {
            if (index < 0 || index >= pool.size()) continue;
            TableString item = pool.get(index);
            // A change to a styled string can stop the app.
            if (item == null || item.hasStyle() || !translatable(item.get())) continue;
            texts.put(index, item.get());
        }
        return texts;
    }

    public static void apply(TableBlock table, Map<Integer, String> translations) {
        TableStringPool pool = table.getTableStringPool();
        for (Map.Entry<Integer, String> item : translations.entrySet()) {
            pool.get(item.getKey()).set(item.getValue());
        }
    }

    private static boolean translatable(String text) {
        if (text == null) return false;
        String trim = text.trim();
        if (trim.length() < 2 || trim.startsWith("res/") || trim.contains("/res/")
                || trim.matches(".*\\.(xml|png|jpg|jpeg|webp|9\\.png|json|ttf|otf|so|dex)$")) {
            return false;
        }
        // A class name, a package name, or an identifier.
        if (trim.matches("^[a-zA-Z0-9_.$]+$") && trim.contains(".")) return false;
        if (!trim.contains(" ") && trim.matches("^[a-zA-Z0-9_.\\-~:]+$")
                && trim.matches(".*[0-9._\\-~:].*")) {
            return false;
        }
        // Vector path data, a function, a color, a link, an address, or a locale.
        if ((trim.matches("^[MmLlHhVvCcSsQqTtAaZz0-9\\s,.\\-]+$") && trim.matches("(?s).*[0-9].*"))
                || trim.matches("^[a-zA-Z\\-]{2,20}\\([0-9.,\\s\\-]*,[0-9.,\\s\\-]*\\)$")
                || trim.matches("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
                || trim.matches("^(https?|ftp)://\\S+$")
                || trim.matches("^[\\w.+-]+@[\\w-]+\\.[\\w.-]+$")
                || trim.matches("^[a-z]{2,3}[_-][A-Z]{2,4}$")) {
            return false;
        }
        if (trim.replaceAll("%\\d*\\$?[sdfSDF]|%%|\\{[a-zA-Z0-9_]+\\}", "").trim().isEmpty()) {
            return false;
        }
        int tags = count(MARKUP.matcher(trim));
        if (tags >= 4 || (tags >= 2 && count(FORMAT.matcher(trim)) >= 2)) return false;
        if (mostlyHebrew(trim)) return false;
        return trim.matches("(?s).*[a-zA-Z\\u00C0-\\uFFFF].*");
    }

    private static int count(Matcher matcher) {
        int count = 0;
        while (matcher.find()) count++;
        return count;
    }

    private static boolean mostlyHebrew(String text) {
        int letters = 0;
        int hebrew = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isLetter(c)) continue;
            letters++;
            if (c >= 0x590 && c <= 0x5FF) hebrew++;
        }
        return letters > 0 && hebrew > letters / 2;
    }
}
