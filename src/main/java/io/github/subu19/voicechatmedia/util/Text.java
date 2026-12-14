package io.github.subu19.voicechatmedia.util;

import net.kyori.adventure.text.Component;

public class Text {
    // Plain text on purpose: track titles/authors are untrusted, MiniMessage would let them inject click events.
    public static Component literal(String text) {
        return Component.text(String.valueOf(text));
    }

    public static Component empty() {
        return Component.empty();
    }
}
