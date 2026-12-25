package kr.kro.backas.web;

import kr.kro.backas.command.music.slash.VolumeSlashCommand;
import kr.kro.backas.music.filter.ConfiguredEqualizer;
import kr.kro.backas.music.filter.KaraokeMode;

import java.util.Arrays;
import java.util.List;

public record LiveOptions(int maxVolume, List<Option> equalizers, List<Option> karaokeModes) {

    public record Option(String id, String name) {
    }

    static final LiveOptions ALL = new LiveOptions(VolumeSlashCommand.MAX_VOLUME,
            Arrays.stream(ConfiguredEqualizer.values()).map(mode -> new Option(mode.name(), mode.getName())).toList(),
            Arrays.stream(KaraokeMode.values()).map(mode -> new Option(mode.name(), mode.getName())).toList());
}
