package net.aquariusnetwork.worldsaver;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.viaversion.nbt.tag.ByteTag;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.DoubleTag;
import com.viaversion.nbt.tag.IntTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.LongTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.util.Map;

public final class TextNbt {
    private TextNbt() {
    }

    public static Tag encode(Component component, boolean modern) {
        JsonElement json = GsonComponentSerializer.gson().serializeToTree(component);
        if (!modern) return new StringTag(json.toString());
        return fromJson(json);
    }

    static Tag fromJson(JsonElement json) {
        if (json.isJsonPrimitive()) {
            JsonPrimitive p = json.getAsJsonPrimitive();
            if (p.isBoolean()) return new ByteTag((byte) (p.getAsBoolean() ? 1 : 0));
            if (p.isNumber()) {
                Number n = p.getAsNumber();
                double d = n.doubleValue();
                if (d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE) return new IntTag((int) d);
                if (d == Math.rint(d)) return new LongTag((long) d);
                return new DoubleTag(d);
            }
            return new StringTag(p.getAsString());
        }
        if (json.isJsonArray()) {
            JsonArray array = json.getAsJsonArray();
            Tag[] tags = new Tag[array.size()];
            boolean same = true;
            for (int i = 0; i < tags.length; i++) {
                tags[i] = fromJson(array.get(i));
                if (i > 0 && tags[i].getClass() != tags[0].getClass()) same = false;
            }
            ListTag<Tag> list = new ListTag<>();
            for (Tag t : tags) {
                if (!same && !(t instanceof CompoundTag)) {
                    CompoundTag wrap = new CompoundTag();
                    wrap.put("", t);
                    list.add(wrap);
                } else {
                    list.add(t);
                }
            }
            return list;
        }
        if (json.isJsonObject()) {
            JsonObject obj = json.getAsJsonObject();
            if (obj.size() == 1 && obj.has("text") && obj.get("text").isJsonPrimitive()) {
                return new StringTag(obj.get("text").getAsString());
            }
            CompoundTag tag = new CompoundTag();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                tag.put(e.getKey(), fromJson(e.getValue()));
            }
            return tag;
        }
        return new StringTag("");
    }
}
