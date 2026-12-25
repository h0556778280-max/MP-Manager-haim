package io.github.abdurazaaqmohammed.feature.apk.translate;

import com.reandroid.apk.ApkModule;
import com.reandroid.archive.InputSource;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlDocument;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.value.ValueType;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Finds the widget and the attribute that show each resource, from the XML files of the APK. */
public final class ContextIndex {

    private ContextIndex() {
    }

    /** Key: resource id. Value: for example "Button text". */
    public static Map<Integer, String> build(ApkModule module) {
        Map<Integer, String> uses = new HashMap<>();
        for (InputSource source : module.getInputSources()) {
            String name = source.getAlias();
            if (!name.startsWith("res/") || !name.endsWith(".xml")) continue;
            try {
                ResXmlDocument document = module.loadResXmlDocument(source);
                visit(document.getDocumentElement(), uses);
            } catch (Exception ignored) {
                // A file that is not binary XML has no context.
            }
        }
        return uses;
    }

    private static void visit(ResXmlElement element, Map<Integer, String> uses) {
        if (element == null) return;
        Iterator<ResXmlAttribute> attributes = element.getAttributes();
        while (attributes.hasNext()) {
            ResXmlAttribute attribute = attributes.next();
            if (attribute.getValueType() != ValueType.REFERENCE) continue;
            String tag = element.getName();
            tag = tag.substring(tag.lastIndexOf('.') + 1);
            uses.putIfAbsent(attribute.getData(), tag + " " + attribute.getName());
        }
        Iterator<ResXmlElement> children = element.getElements();
        while (children.hasNext()) visit(children.next(), uses);
    }
}
