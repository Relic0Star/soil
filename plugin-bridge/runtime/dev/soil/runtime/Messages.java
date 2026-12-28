package dev.soil.runtime;

import net.kyori.adventure.text.*;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.chat.ComponentSerializer;

final class Messages {
    private Messages() {}
    static Component legacy(String text) { return LegacyComponentSerializer.legacySection().deserialize(text); }
    static String json(Component text) { return GsonComponentSerializer.gson().serialize(text); }
    static String plain(Component text) { return PlainTextComponentSerializer.plainText().serialize(text); }
    static Component component(Object value) {
        if (value instanceof ComponentLike c) return c.asComponent();
        if (value instanceof String s) return legacy(s);
        if (value instanceof BaseComponent single) value=new BaseComponent[]{single};
        if (value instanceof BaseComponent[] components)
            return GsonComponentSerializer.gson().deserialize(ComponentSerializer.toString(components));
        throw new IllegalArgumentException("Expected a string or chat component");
    }
}
