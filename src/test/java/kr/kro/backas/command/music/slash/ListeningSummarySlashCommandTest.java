package kr.kro.backas.command.music.slash;

import kr.kro.backas.music.listening.summary.SummaryRenderer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ListeningSummarySlashCommandTest {

    @Test
    void pageFilesSurviveTheButtonId() {
        List<String> files = List.of(SummaryRenderer.Page.SUMMARY.file(), SummaryRenderer.Page.PATTERN.stillFile(),
                SummaryRenderer.Page.RANKING.file());
        String kinds = ListeningSummarySlashCommand.kinds(files);
        assertEquals("wp-w", kinds);
        assertEquals(files, ListeningSummarySlashCommand.files(kinds));
        assertEquals(SummaryRenderer.Page.PATTERN.stillFile(),
                ListeningSummarySlashCommand.fileFor(ListeningSummarySlashCommand.files(kinds), SummaryRenderer.Page.PATTERN));
    }
}
