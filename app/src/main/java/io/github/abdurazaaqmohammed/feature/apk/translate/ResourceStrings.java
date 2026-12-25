package io.github.abdurazaaqmohammed.feature.apk.translate;

import com.reandroid.arsc.array.ResValueMapArray;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.container.SpecTypePair;
import com.reandroid.arsc.value.AttributeType;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValueMap;
import com.reandroid.arsc.value.ValueItem;
import com.reandroid.arsc.value.ValueType;
import com.reandroid.xml.StyleDocument;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads and writes the strings, string arrays, and plurals of a resource table. */
public final class ResourceStrings {

    public static final String STRING = "string";
    public static final String ARRAY = "array";
    public static final String PLURALS = "plurals";

    /** One text: a string, an array item, or one quantity of a plural. */
    public static final class Unit {
        public int packageId;
        public String type;
        public String name;
        public int entryId;
        public int resourceId;
        /** Array: item index. Plural: attribute id of the quantity. String: 0. */
        public int key;
        public String source;
        /** Translation that is in the APK now, or null. */
        public String existing;
        /** New translation, or null if the text stays as it is. */
        public String result;
        public boolean failed;

        public String quantity() {
            if (!PLURALS.equals(type)) return null;
            AttributeType attribute = AttributeType.valueOf(key);
            return attribute == null ? null : attribute.getName();
        }
    }

    private ResourceStrings() {
    }

    /**
     * @param missingOnly skip resources that have a translation
     * @param addTwo add the "two" quantity to plurals that do not have it (Hebrew)
     */
    public static List<Unit> collect(TableBlock table, String sourceQualifiers,
                                     String targetQualifiers, boolean missingOnly, boolean addTwo) {
        List<Unit> units = new ArrayList<>();
        for (PackageBlock pkg : table.listPackages()) {
            for (SpecTypePair spec : pkg.listSpecTypePairs()) {
                String type = spec.getTypeName();
                if (!STRING.equals(type) && !ARRAY.equals(type) && !PLURALS.equals(type)) continue;
                TypeBlock base = find(spec, "");
                if (base == null) continue;
                TypeBlock from = find(spec, sourceQualifiers);
                TypeBlock to = find(spec, targetQualifiers);
                for (Entry entry : base.listEntries(true)) {
                    if (entry == null || entry.isNull()) continue;
                    int id = entry.getId();
                    Entry target = get(to, id);
                    if (missingOnly && target != null) continue;
                    Entry source = get(from, id);
                    if (source == null) source = entry;
                    Map<Integer, String> texts = read(source, type);
                    Map<Integer, String> present = target == null ? null : read(target, type);
                    if (addTwo && PLURALS.equals(type)) {
                        String other = texts.get(AttributeType.OTHER.getId());
                        if (other != null && !texts.containsKey(AttributeType.TWO.getId())) {
                            texts.put(AttributeType.TWO.getId(), other);
                        }
                    }
                    for (Map.Entry<Integer, String> item : texts.entrySet()) {
                        Unit unit = new Unit();
                        unit.packageId = pkg.getId();
                        unit.type = type;
                        unit.name = entry.getName();
                        unit.entryId = id;
                        unit.resourceId = entry.getResourceId();
                        unit.key = item.getKey();
                        unit.source = item.getValue();
                        unit.existing = present == null ? null : present.get(item.getKey());
                        units.add(unit);
                    }
                }
            }
        }
        return units;
    }

    /** Writes the units that have a result. Returns the number of texts that were written. */
    public static int apply(TableBlock table, List<Unit> units, String sourceQualifiers,
                            String targetQualifiers) {
        Map<String, List<Unit>> resources = new LinkedHashMap<>();
        for (Unit unit : units) {
            resources.computeIfAbsent(unit.packageId + "/" + unit.type + "/" + unit.entryId,
                    k -> new ArrayList<>()).add(unit);
        }
        int applied = 0;
        for (List<Unit> group : resources.values()) {
            boolean any = false;
            for (Unit unit : group) any |= unit.result != null;
            if (!any) continue;
            Unit first = group.get(0);
            SpecTypePair spec = spec(table, first.packageId, first.type);
            if (spec == null) continue;
            TypeBlock base = find(spec, "");
            Entry original = get(base, first.entryId);
            if (original == null) continue;
            TypeBlock to = find(spec, targetQualifiers);
            if (to == null) to = create(spec, base, targetQualifiers);
            Entry source = get(find(spec, sourceQualifiers), first.entryId);
            if (source == null) source = original;
            Entry entry = to.getOrCreateEntry((short) first.entryId);
            if (STRING.equals(first.type)) {
                write(entry, first.result);
                applied++;
            } else {
                if (!entry.isNull()) entry.setNull(true);
                entry.merge(source);
                ResValueMapArray maps = entry.getResValueMapArray();
                Map<Integer, Unit> byKey = new LinkedHashMap<>();
                for (Unit unit : group) byKey.put(unit.key, unit);
                for (int i = 0; i < maps.size(); i++) {
                    ResValueMap item = maps.get(i);
                    Unit unit = byKey.remove(PLURALS.equals(first.type) ? item.getNameId() : i);
                    if (unit == null) continue;
                    if (unit.result != null) {
                        write(item, unit.result);
                        applied++;
                    } else if (unit.existing != null) {
                        write(item, unit.existing);
                    }
                }
                if (PLURALS.equals(first.type)) {
                    // Quantities that the source does not have, for example "two".
                    for (Unit unit : byKey.values()) {
                        String value = unit.result != null ? unit.result : unit.existing;
                        if (value == null) continue;
                        ResValueMap item = maps.createNext();
                        item.setNameId(unit.key);
                        write(item, value);
                        applied++;
                    }
                    maps.sort();
                }
            }
            if (original.getSpecReference() >= 0) entry.setSpecReference(original.getSpecReference());
        }
        return applied;
    }

    private static Map<Integer, String> read(Entry entry, String type) {
        Map<Integer, String> texts = new LinkedHashMap<>();
        if (STRING.equals(type)) {
            if (!entry.isComplex() && entry.getResValue().getValueType() == ValueType.STRING) {
                String text = text(entry.getResValue());
                if (text != null) texts.put(0, text);
            }
        } else if (entry.isComplex()) {
            ResValueMapArray maps = entry.getResValueMapArray();
            for (int i = 0; i < maps.size(); i++) {
                ResValueMap item = maps.get(i);
                if (item.getValueType() != ValueType.STRING) continue;
                String text = text(item);
                if (text != null) texts.put(PLURALS.equals(type) ? item.getNameId() : i, text);
            }
        }
        return texts;
    }

    private static String text(ValueItem item) {
        StyleDocument style = item.getValueAsStyleDocument();
        if (style != null && style.hasElements()) return style.getXml(false);
        return item.getValueAsString();
    }

    private static StyleDocument style(String text) {
        if (text.indexOf('<') < 0 || text.indexOf('>') < 0) return null;
        try {
            StyleDocument document = new StyleDocument();
            document.parseString(text);
            return document.hasElements() ? document : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void write(ValueItem item, String text) {
        StyleDocument style = style(text);
        if (style != null) item.setValueAsString(style);
        else item.setValueAsString(text);
    }

    private static void write(Entry entry, String text) {
        StyleDocument style = style(text);
        if (style != null) entry.setValueAsString(style);
        else entry.setValueAsString(text);
    }

    private static Entry get(TypeBlock block, int id) {
        if (block == null) return null;
        Entry entry = block.getEntry((short) id);
        return entry == null || entry.isNull() ? null : entry;
    }

    private static SpecTypePair spec(TableBlock table, int packageId, String type) {
        for (PackageBlock pkg : table.listPackages()) {
            if (packageId != pkg.getId()) continue;
            for (SpecTypePair spec : pkg.listSpecTypePairs()) {
                if (type.equals(spec.getTypeName())) return spec;
            }
        }
        return null;
    }

    private static TypeBlock find(SpecTypePair spec, String qualifiers) {
        Iterator<TypeBlock> blocks = spec.getTypeBlocks();
        while (blocks.hasNext()) {
            TypeBlock block = blocks.next();
            String own = block.getQualifiers();
            if (own == null) own = "";
            if (!own.isEmpty() && !own.startsWith("-")) own = "-" + own;
            if (own.equals(qualifiers)) return block;
        }
        return null;
    }

    private static TypeBlock create(SpecTypePair spec, TypeBlock base, String qualifiers) {
        String typeName = base.getTypeName();
        TypeBlock block = spec.getOrCreateTypeBlock(qualifiers);
        if (!base.isSparse()) block.getHeaderBlock().setOffsetType(base.getHeaderBlock().getOffsetType());
        int count = Math.max(base.getEntryArray().size(), spec.getHighestEntryId() + 1);
        if (count > block.getEntryArray().size()) block.ensureEntriesCount(count);
        block.setTypeName(typeName);
        spec.sortTypes();
        return block;
    }
}
