package dev.lexawhatt.astraengine.worldgen;

import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Copies common singleton codec results without walking a map and wrapping an iterator on every save. */
final class UniformPaletteNbt {
    private UniformPaletteNbt() { }

    static Supplier<Tag> template(Tag encoded) {
        if (encoded instanceof CompoundTag root && root.size() == 1
                && root.get("palette") instanceof ListTag list && list.size() == 1) {
            Tag entry = list.get(0);
            if (entry instanceof StringTag biome) { return () -> singleton(biome); }
            if (entry instanceof CompoundTag state && state.size() == 1
                    && state.get("Name") instanceof StringTag name) {
                return () -> {
                    var block = new CompoundTag(1);
                    block.put("Name", name);
                    return singleton(block);
                };
            }
        }
        // Properties, additional fields and alternate codec shapes retain the full host copy.
        Tag original = encoded.copy();
        return original::copy;
    }

    private static Tag singleton(Tag entry) {
        var palette = new ListTag(1);
        palette.add(entry);
        var result = new CompoundTag(1);
        result.put("palette", palette);
        return result;
    }
}
