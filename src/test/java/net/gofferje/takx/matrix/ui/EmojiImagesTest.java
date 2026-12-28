package net.gofferje.takx.matrix.ui;

import org.junit.jupiter.api.Test;

import javax.swing.ImageIcon;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class EmojiImagesTest
{
    private static final List<String> MATRIX_SAS_EMOJI = List.of(
        "🐶", "🐱", "🦁", "🐎", "🦄", "🐷", "🐘", "🐰", "🐼", "🐓", "🐧", "🐢", "🐟", "🐙", "🦋", "🌷",
        "🌳", "🌵", "🍄", "🌏", "🌙", "☁️", "🔥", "🍌", "🍎", "🍓", "🌽", "🍕", "🎂", "❤️", "😀", "🤖",
        "🎩", "👓", "🔧", "🎅", "👍", "☂️", "⌛", "⏰", "🎁", "💡", "📕", "✏️", "📎", "✂️", "🔒", "🔑",
        "🔨", "☎️", "🏁", "🚂", "🚲", "✈️", "🚀", "🏆", "⚽", "🎸", "🎺", "🔔", "⚓", "🎧", "📁", "📌");

    @Test
    void allMatrixSasEmojiResourcesLoad()
    {
        assertThat(MATRIX_SAS_EMOJI).hasSize(64);
        for (String symbol : MATRIX_SAS_EMOJI)
        {
            ImageIcon icon = EmojiImages.icon(symbol, 56);
            assertThat(icon).as("emoji %s (%s)", symbol, EmojiImages.resourceKey(symbol)).isNotNull();
            assertThat(icon.getIconWidth()).isEqualTo(56);
            assertThat(icon.getIconHeight()).isEqualTo(56);
        }
    }

    @Test
    void variationSelectorsAreStrippedFromResourceNames()
    {
        assertThat(EmojiImages.resourceKey("☁️")).isEqualTo("2601");
        assertThat(EmojiImages.resourceKey("❤️")).isEqualTo("2764");
        assertThat(EmojiImages.resourceKey("🐶")).isEqualTo("1f436");
        assertThat(EmojiImages.icon("", 56)).isNull();
        assertThat(EmojiImages.icon(null, 56)).isNull();
    }
}
