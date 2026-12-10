package kr.kro.backas.command.music.slash;

import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.config.Config;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.MusicPlayerController;
import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.listening.summary.ListeningSummaries;
import kr.kro.backas.music.listening.summary.Period;
import kr.kro.backas.music.listening.summary.SummaryEncoder;
import kr.kro.backas.music.listening.summary.SummaryRenderer;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.container.ContainerChildComponent;
import net.dv8tion.jda.api.components.mediagallery.MediaGallery;
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.utils.FileUpload;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;

public class ListeningSummarySlashCommand extends ListenerAdapter implements SlashCommandSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(ListeningSummarySlashCommand.class);
    public static final String COMMAND_NAME = "청취요약";
    public static final String PERIOD_ARGUMENT = "기간";
    static final String PREFIX = "lsum";
    static final String TAB = "t";
    static final String PERIOD = "p";
    private static final String SEPARATOR = ":";

    private volatile ListeningSummaries summaries;

    @Override
    public String getDescription() {
        return "내 청취 기록을 AI 가 요약한 카드로 보여줍니다";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME + " (" + PERIOD_ARGUMENT + ")";
    }

    @Override
    public SlashCommandData buildCommand() {
        OptionData period = new OptionData(OptionType.STRING, PERIOD_ARGUMENT, "요약할 기간 (기본 " + Period.DEFAULT.label() + ")", false);
        for (Period value : Period.values()) period.addChoice(value.label(), value.key());
        return Commands.slash(COMMAND_NAME, getDescription()).addOptions(period);
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        ListeningStore store = Main.getLuffia().getMusicPlayerController().getListeningStore();
        if (guild == null || member == null) {
            event.reply("서버에서만 쓸 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        if (!store.isEnabled()) {
            event.replyEmbeds(MusicEmbeds.error(member, "청취 기록을 쓰지 않는 봇입니다",
                    "이 봇은 청취 기록을 수집하지 않아 요약을 만들 수 없습니다.").build()).setEphemeral(true).queue();
            return;
        }
        if (store.isOptedOut(member.getIdLong())) {
            event.reply("청취 기록 수집을 꺼 두어서 요약을 만들 수 없습니다. `/" + ListeningSlashCommand.COMMAND_NAME + "` 에서 다시 켤 수 있습니다.")
                    .setEphemeral(true).queue();
            return;
        }
        OptionMapping option = event.getOption(PERIOD_ARGUMENT);
        Period period = Period.of(option == null ? null : option.getAsString());
        long owner = member.getIdLong();
        event.deferReply(true).queue(hook -> generate(hook, guild, member, period, status -> progress(status, owner, period, null)),
                e -> LOGGER.debug("failed to defer the listening summary", e));
    }

    private void generate(InteractionHook hook, Guild guild, Member member, Period period, Function<String, Container> progressView) {
        long owner = member.getIdLong();
        SequentialHookEditor editor = new SequentialHookEditor(hook);
        summaries().build(guild, member, period, status -> editor.edit(progressView.apply(status))).whenComplete((built, error) -> {
            if (error != null) {
                LOGGER.warn("could not build the listening summary for {}", owner, error);
                fail(editor, hook, owner, period);
                return;
            }
            try {
                if (built.isEmpty()) {
                    Container empty = notice(built.range().title() + " 동안 들은 기록이 없습니다. 노래봇으로 노래를 들으면 기록이 쌓입니다.", owner, period);
                    editor.finish(() -> hook.editOriginalComponents(empty).useComponentsV2(true).setFiles().submit());
                    return;
                }
                List<FileUpload> files = new ArrayList<>();
                List<String> names = new ArrayList<>();
                for (SummaryEncoder.Encoded page : built.pages()) {
                    files.add(FileUpload.fromData(page.data(), page.fileName()));
                    names.add(page.fileName());
                }
                Color accent = built.style() == null ? MusicEmbeds.PRIMARY : built.style().accent();
                Container done = view(owner, period, SummaryRenderer.Page.SUMMARY, names, accent, false, null);
                editor.finish(() -> hook.editOriginalComponents(done).useComponentsV2(true).setFiles(files).submit()
                        .whenComplete((sent, e) -> {
                            if (e == null) return;
                            LOGGER.warn("failed to send the listening summary: {}", e.toString());
                            hook.editOriginalComponents(failure(owner, period)).useComponentsV2(true).setFiles()
                                    .queue(null, f -> LOGGER.debug("failed to report a summary error", f));
                        }));
            } catch (RuntimeException e) {
                LOGGER.warn("could not show the listening summary for {}", owner, e);
                fail(editor, hook, owner, period);
            }
        });
    }

    private static void fail(SequentialHookEditor editor, InteractionHook hook, long owner, Period period) {
        Container failure = failure(owner, period);
        editor.finish(() -> hook.editOriginalComponents(failure).useComponentsV2(true).setFiles().submit());
    }

    private static Container failure(long owner, Period period) {
        return notice("요약을 만들지 못했습니다. 잠시 뒤 다시 시도해 주세요.", owner, period);
    }

    static Container progress(String status, long owner, Period period, @Nullable Color accent) {
        return Container.of(TextDisplay.of("### " + period.label() + " 청취 요약\n-# " + status),
                        ActionRow.of(periodMenu(owner, period, SummaryRenderer.Page.SUMMARY, true)))
                .withAccentColor(accent == null ? MusicEmbeds.PRIMARY : accent);
    }

    private ListeningSummaries summaries() {
        ListeningSummaries current = summaries;
        if (current != null) return current;
        synchronized (this) {
            if (summaries == null) {
                MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
                summaries = new ListeningSummaries(controller.getListeningStore(), controller.getAiTrackTagger(),
                        controller.getTranslationClient(), new SummaryEncoder(Config.get().musicPlayer().motionBanner().ffmpeg()));
            }
            return summaries;
        }
    }

    static Container view(long owner, Period period, SummaryRenderer.Page page, List<String> files, Color accent, boolean busy,
                          @Nullable String status) {
        List<ContainerChildComponent> children = new ArrayList<>();
        String file = fileFor(files, page);
        if (file != null) children.add(MediaGallery.of(MediaGalleryItem.fromUrl("attachment://" + file)));
        if (status != null) children.add(TextDisplay.of("-# " + status));
        List<Button> tabs = new ArrayList<>();
        for (SummaryRenderer.Page tab : SummaryRenderer.Page.values()) {
            String id = String.join(SEPARATOR, PREFIX, TAB, tab.name(), String.valueOf(owner), period.key(), hex(accent));
            Button button = tab == page ? Button.primary(id, tab.label()) : Button.secondary(id, tab.label());
            tabs.add(busy || fileFor(files, tab) == null ? button.asDisabled() : button);
        }
        children.add(ActionRow.of(tabs));
        children.add(ActionRow.of(periodMenu(owner, period, page, busy)));
        return Container.of(children).withAccentColor(accent);
    }

    static StringSelectMenu periodMenu(long owner, Period selected, SummaryRenderer.Page page, boolean busy) {
        ZonedDateTime now = ZonedDateTime.now(Period.ZONE);
        List<SelectOption> options = new ArrayList<>();
        for (Period period : Period.values()) {
            Period.Range range = period.range(now);
            options.add(SelectOption.of("기간 · " + period.optionLabel(now), period.key())
                    .withDescription(range.dates())
                    .withDefault(period == selected));
        }
        StringSelectMenu menu = StringSelectMenu.create(String.join(SEPARATOR, PREFIX, PERIOD, String.valueOf(owner), page.name()))
                .setPlaceholder(busy ? "요약을 만드는 중…" : "기간 선택")
                .addOptions(options)
                .build();
        return busy ? menu.asDisabled() : menu;
    }

    private static Container notice(String text, long owner, Period period) {
        return Container.of(TextDisplay.of(text), ActionRow.of(periodMenu(owner, period, SummaryRenderer.Page.SUMMARY, false)))
                .withAccentColor(MusicEmbeds.PRIMARY);
    }

    @Nullable
    static String fileFor(List<String> files, SummaryRenderer.Page page) {
        String prefix = "listening-" + page.name().toLowerCase(Locale.ROOT) + ".";
        for (String file : files) {
            if (file.startsWith(prefix)) return file;
        }
        return null;
    }

    private static String hex(Color color) {
        return String.format("%06x", color.getRGB() & 0xffffff);
    }

    @Nullable
    static String[] parse(String componentId) {
        String[] parts = componentId.split(SEPARATOR);
        return parts.length >= 2 && PREFIX.equals(parts[0]) ? parts : null;
    }

    private static boolean isOwner(GenericComponentInteractionCreateEvent event, String owner) {
        if (event.getUser().getId().equals(owner)) return true;
        event.reply("다른 사람의 청취 요약입니다. `/" + COMMAND_NAME + "` 로 내 요약을 만들 수 있습니다.").setEphemeral(true)
                .queue(null, e -> LOGGER.debug("failed to refuse a summary interaction", e));
        return false;
    }

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String[] parts = parse(event.getComponentId());
        if (parts == null || !TAB.equals(parts[1]) || parts.length < 6) return;
        if (!isOwner(event, parts[3])) return;
        SummaryRenderer.Page page;
        try {
            page = SummaryRenderer.Page.valueOf(parts[2]);
        } catch (IllegalArgumentException e) {
            event.deferEdit().queue();
            return;
        }
        Color accent = new Color(Integer.parseInt(parts[5], 16));
        List<String> files = attachmentNames(event.getMessage());
        event.editComponents(view(event.getUser().getIdLong(), Period.of(parts[4]), page, files, accent, false, null))
                .useComponentsV2(true)
                .queue(null, e -> LOGGER.debug("failed to switch the summary page", e));
    }

    @Override
    public void onStringSelectInteraction(@NotNull StringSelectInteractionEvent event) {
        String[] parts = parse(event.getComponentId());
        if (parts == null || !PERIOD.equals(parts[1]) || parts.length < 4) return;
        if (!isOwner(event, parts[2])) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        ListeningStore store = Main.getLuffia().getMusicPlayerController().getListeningStore();
        if (!store.isEnabled() || store.isOptedOut(event.getUser().getIdLong())) {
            event.reply("청취 기록 수집을 꺼 두어서 요약을 만들 수 없습니다. `/" + ListeningSlashCommand.COMMAND_NAME + "` 에서 다시 켤 수 있습니다.")
                    .setEphemeral(true).queue(null, e -> LOGGER.debug("failed to refuse a period change", e));
            return;
        }
        if (guild == null || member == null || event.getValues().isEmpty()) {
            event.deferEdit().queue();
            return;
        }
        Period period = Period.of(event.getValues().get(0));
        List<String> files = attachmentNames(event.getMessage());
        Color accent = event.getMessage().getComponentTree().findAll(Container.class).stream()
                .map(Container::getAccentColor).filter(Objects::nonNull).findFirst().orElse(MusicEmbeds.PRIMARY);
        SummaryRenderer.Page current = SummaryRenderer.Page.SUMMARY;
        try {
            current = SummaryRenderer.Page.valueOf(parts[3]);
        } catch (IllegalArgumentException ignored) {
        }
        long owner = member.getIdLong();
        SummaryRenderer.Page shown = current;
        Function<String, Container> progressView = files.isEmpty()
                ? status -> progress(status, owner, period, accent)
                : status -> view(owner, period, shown, files, accent, true, period.label() + " 요약 · " + status);
        event.editComponents(progressView.apply("시작하는 중…")).useComponentsV2(true)
                .queue(done -> generate(event.getHook(), guild, member, period, progressView),
                        e -> LOGGER.debug("failed to start a period change", e));
    }

    private static List<String> attachmentNames(Message message) {
        List<String> names = new ArrayList<>();
        for (Message.Attachment attachment : message.getAttachments()) names.add(attachment.getFileName());
        return names;
    }
}
