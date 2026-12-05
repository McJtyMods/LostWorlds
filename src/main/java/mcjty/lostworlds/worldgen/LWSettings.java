package mcjty.lostworlds.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.StringRepresentable;

import java.util.Optional;

public record LWSettings(LostWorldType type, FogColor fogColor, Integer seaLevel, Integer noiseSeaLevel) {
    public static final Codec<LWSettings> CODEC = RecordCodecBuilder.create((instance) -> instance.group(
                    StringRepresentable.fromEnum(LostWorldType::values).fieldOf("type").forGetter(LWSettings::type),
                    StringRepresentable.fromEnum(FogColor::values).fieldOf("fog").forGetter(LWSettings::fogColor),
                    Codec.intRange(-64, 384).optionalFieldOf("sea_level").forGetter(s -> Optional.ofNullable(s.seaLevel())),
                    Codec.intRange(-64, 384).optionalFieldOf("noise_sea_level").forGetter(s -> Optional.ofNullable(s.noiseSeaLevel())))
            .apply(instance, instance.stable((type, fog, sea, noiseSea) -> new LWSettings(type, fog, sea.orElse(null), noiseSea.orElse(null)))));

    public LWSettings(LostWorldType type, FogColor fogColor, Integer seaLevel) {
        this(type, fogColor, seaLevel, null);
    }

    public boolean hasCustomSea() {
        return type.supportsCustomSea() && this.seaLevel != null;
    }
}
