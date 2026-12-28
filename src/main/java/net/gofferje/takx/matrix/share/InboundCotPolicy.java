package net.gofferje.takx.matrix.share;

import gov.tak.api.cot.event.CotAttribute;
import gov.tak.api.cot.event.CotDetail;
import gov.tak.api.cot.event.CotEvent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure inbound ODMatrix map-item policy matching ODMatrix's CotRules. */
@SuppressWarnings({
    "PMD.CognitiveComplexity",
    "PMD.GodClass",
    "PMD.UseObjectForClearerAPI"
})
public final class InboundCotPolicy
{
    public static final int MAX_COT_UTF8_BYTES = 16 * 1024;
    public static final int MAX_UID_CHARS = 200;
    private static final int MAX_SENDER_NAME_CHARS = 64;
    private static final int MAX_SENDER_ID_CHARS = 200;

    private static final Set<String> TOP_DETAILS = Set.of(
        "contact", "usericon", "color", "__milsym", "__milicon", "precisionlocation",
        "status", "archive", "labels_on", "height", "height_unit", "ce_human_input",
        "strokeColor", "strokeWeight", "strokeStyle", "fillColor", "shape", "__shapeExtras",
        "link", "link_attr", "__routeinfo", "__navcues", "range", "bearing", "inclination",
        "rangeUnits", "bearingUnits", "northRef");
    private static final Set<String> NEVER_BELOW = Set.of(
        "contact", "__group", "image", "__video", "fileshare", "emergency", "__chat", "remarks");

    private InboundCotPolicy()
    {
    }

    public enum Refusal
    {
        SIZE("This map item is not valid, so it stays off the map."),
        MARKUP("This map item is not valid, so it stays off the map."),
        KIND("This kind of item does not come in over Matrix."),
        TRACK("Tracks do not come in over Matrix."),
        UID("This map item is not valid, so it stays off the map."),
        OWN_MARKER("This item would replace your own marker, so it stays off the map."),
        CONTACT("This item would replace a TAK contact, so it stays off the map."),
        OTHER_SOURCE("An item with the same ID came from elsewhere, so this one stays off the map."),
        OTHER_SERVER("Map items come in only from people on this server."),
        RATE("Too many map items from this person. Try again in a minute.");

        private final String explanation;

        Refusal(String explanation)
        {
            this.explanation = explanation;
        }

        public String message()
        {
            return explanation;
        }
    }

    public static Refusal validateMarkup(String xml)
    {
        if (xml == null || xml.isEmpty()
            || xml.getBytes(StandardCharsets.UTF_8).length > MAX_COT_UTF8_BYTES)
        {
            return Refusal.SIZE;
        }
        String lower = xml.toLowerCase(Locale.ROOT);
        if (lower.contains("<!doctype") || lower.contains("<!entity"))
        {
            return Refusal.MARKUP;
        }
        return null;
    }

    public static boolean isAllowedType(String type, String how)
    {
        if (type == null || type.isBlank())
        {
            return false;
        }
        if (type.startsWith("a-"))
        {
            return how == null || !how.startsWith("m-");
        }
        return type.startsWith("b-m-p-")
            || type.startsWith("u-d-")
            || type.startsWith("u-rb-a")
            || "b-m-r".equals(type);
    }

    public static Refusal validateEvent(
        String type,
        String how,
        String uid,
        String senderId,
        String ownUserId,
        String ownUid,
        boolean contact,
        boolean exists,
        String placedBy)
    {
        return validateEvent(type, how, uid, senderId, ownUserId, ownUid, contact, exists,
            placedBy, false);
    }

    public static Refusal validateEvent(
        String type,
        String how,
        String uid,
        String senderId,
        String ownUserId,
        String ownUid,
        boolean contact,
        boolean exists,
        String placedBy,
        boolean allowOtherServer)
    {
        if (type == null || type.isBlank())
        {
            return Refusal.KIND;
        }
        if (!isAllowedType(type, how))
        {
            return type.startsWith("a-") && how != null && how.startsWith("m-")
                ? Refusal.TRACK : Refusal.KIND;
        }
        if (uid == null || uid.isEmpty()
            || uid.length() > MAX_UID_CHARS
            || uid.contains("/") || uid.contains("\\") || uid.contains("..")
            || uid.chars().anyMatch(Character::isISOControl))
        {
            return Refusal.UID;
        }
        String senderServer = serverPart(senderId);
        String ownServer = serverPart(ownUserId);
        if (!allowOtherServer && (senderServer.isEmpty() || !senderServer.equals(ownServer)))
        {
            return Refusal.OTHER_SERVER;
        }
        if (ownUid != null && !ownUid.isBlank() && ownUid.equals(uid))
        {
            return Refusal.OWN_MARKER;
        }
        if (contact)
        {
            return Refusal.CONTACT;
        }
        if (exists && (placedBy == null || !placedBy.equals(senderId)))
        {
            return Refusal.OTHER_SOURCE;
        }
        return null;
    }

    private static String serverPart(String userId)
    {
        if (userId == null)
        {
            return "";
        }
        int colon = userId.indexOf(':');
        return colon < 0 || colon == userId.length() - 1 ? "" : userId.substring(colon + 1);
    }

    public static void pruneAndAttribute(CotEvent event, String senderId, String senderName)
    {
        CotDetail original = event.getDetail();
        CotDetail detail = original == null ? new CotDetail("detail") : new CotDetail(original);
        CotDetail remarksNode = detail.getFirstChildByName("remarks");
        String said = remarksNode == null ? null : remarksNode.getInnerText();
        pruneDetail(detail, true);
        String displayName = sanitizeLine(
            senderName == null || senderName.isBlank() ? senderId : senderName,
            MAX_SENDER_NAME_CHARS);
        String safeSender = sanitizeLine(senderId == null ? "" : senderId, MAX_SENDER_ID_CHARS);
        String attribution = "Shared by " + displayName + " (" + safeSender + ") over Matrix";
        CotDetail remarks = new CotDetail("remarks");
        remarks.setInnerText(combineRemarks(attribution, said));
        detail.addChild(remarks);
        event.setDetail(detail);
    }

    public static String combineRemarks(String attribution, String original)
    {
        String cleaned = original == null ? "" : sanitizeMultiline(original);
        return cleaned.isEmpty() ? attribution : attribution + "\n" + cleaned;
    }

    public static void pruneDetail(CotDetail parent, boolean top)
    {
        List<CotDetail> children = new ArrayList<>(parent.getChildren());
        for (CotDetail child : children)
        {
            String elementName = child.getElementName() == null ? "" : child.getElementName();
            if (!keepDetail(elementName, top) || hasUrlAttribute(child))
            {
                parent.removeChild(child);
                continue;
            }
            CotAttribute[] attributes = child.getAttributes();
            if (attributes != null)
            {
                for (CotAttribute attribute : attributes)
                {
                    if (attribute != null && !keepAttribute(elementName, attribute.getName()))
                    {
                        child.removeAttribute(attribute.getName());
                    }
                }
            }
            pruneDetail(child, false);
        }
    }

    private static boolean hasUrlAttribute(CotDetail detail)
    {
        CotAttribute[] attributes = detail.getAttributes();
        if (attributes == null)
        {
            return false;
        }
        for (CotAttribute attribute : attributes)
        {
            if (attribute != null && "url".equals(attribute.getName()))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean keepDetail(String elementName, boolean top)
    {
        return top ? TOP_DETAILS.contains(elementName) : !NEVER_BELOW.contains(elementName);
    }

    private static boolean keepAttribute(String elementName, String attribute)
    {
        return !"contact".equals(elementName) || "callsign".equals(attribute);
    }

    public static String sanitizeLine(String text, int maxChars)
    {
        return sanitize(text, false, maxChars);
    }

    public static String sanitizeMultiline(String text)
    {
        return sanitize(text, true, Integer.MAX_VALUE);
    }

    private static String sanitize(String text, boolean allowNewline, int maxChars)
    {
        if (text == null)
        {
            return "";
        }
        StringBuilder cleaned = new StringBuilder();
        int count = 0;
        int offset = 0;
        while (offset < text.length() && count < maxChars)
        {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (allowNewline && codePoint == '\n')
            {
                cleaned.appendCodePoint(codePoint);
                count++;
                continue;
            }
            if (Character.isISOControl(codePoint))
            {
                continue;
            }
            int type = Character.getType(codePoint);
            if (type == Character.FORMAT
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR)
            {
                continue;
            }
            cleaned.appendCodePoint(codePoint);
            count++;
        }
        return cleaned.toString().trim();
    }
}
