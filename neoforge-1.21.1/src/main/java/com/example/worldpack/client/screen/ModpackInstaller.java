package com.example.worldpack.client.screen;

import com.example.worldpack.core.Modpack;
import com.example.worldpack.core.ModpackFit;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Side;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Installing one Modrinth modpack as a pack, shared by the home page and the list browser so the
 * two can never install differently. Blocks on the network: call it from a worker thread.
 */
final class ModpackInstaller {

    /** How it went, as the line a screen shows. */
    record Outcome(boolean ok, Component message) {
    }

    private ModpackInstaller() {
    }

    /**
     * Turns the installer's per-file callback into status lines - "Getting X... 37 / 154 files" -
     * passing on only the ones that changed, since the callback fires for every file checked.
     * Called on the worker thread; the screen hands the line to the render thread itself.
     */
    static Modpack.Progress counter(Consumer<Component> report, String key, String name) {
        return new Modpack.Progress() {
            private int done = -1;
            private int total;
            private long shownTenths = -1;

            @Override
            public void at(int done, int total) {
                if (done == this.done) return;
                this.done = done;
                this.total = total;
                this.shownTenths = -1;
                report.accept(Component.translatable(key, name, done, total)
                        .withStyle(ChatFormatting.GRAY));
            }

            @Override
            public void file(String file, long got, long size) {
                // Only for big files: a long wait on one file is what looked like a freeze.
                if (size < 2L * 1024 * 1024) return;
                long tenths = got * 10 / (1024 * 1024);
                if (tenths == this.shownTenths) return;
                this.shownTenths = tenths;
                report.accept(Component.translatable(key, name, Math.max(0, this.done),
                                this.total)
                        .append(Component.literal("  -  " + file + " " + mb(got) + " / "
                                + mb(size) + " MB"))
                        .withStyle(ChatFormatting.GRAY));
            }
        };
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }

    /**
     * @param chosen a specific build, or null for the newest stable one (the newest of anything
     *               when a pack has never had a stable build, which is normal for a modpack under
     *               active development)
     */
    static Outcome install(Path gameDir, String loader, String mcVersion,
                           ModrinthBrowse.Project project, ModrinthBrowse.Release chosen,
                           Consumer<Component> report) {
        // An explicit pick is still the starting point, but the list is wanted either way: it is
        // where the older builds come from when the first one needs a newer loader than this.
        List<ModrinthBrowse.Release> all =
                ModrinthBrowse.versions(project.slug(), loader, mcVersion);
        if (chosen == null && all.isEmpty()) {
            return new Outcome(false, Component.translatable("worldpack.modpacks.no_versions")
                    .withStyle(ChatFormatting.YELLOW));
        }

        report.accept(Component.translatable("worldpack.modpacks.downloading_file", project.title())
                .withStyle(ChatFormatting.GRAY));
        // The archive itself, hash-checked on arrival - for the newest build this game can run,
        // which is not always the newest build. See ModpackFit.
        ModpackFit.Fit fit = ModpackFit.fetch(gameDir, project.slug(), all, chosen, Side.CLIENT,
                PackTransfer.Platform.current(), (release, got, size) -> {
                    var line = Component.translatable("worldpack.modpacks.downloading_file",
                            project.title());
                    if (release != null) line.append(Component.literal(" (" + release.number() + ")"));
                    if (size >= 2L * 1024 * 1024) {
                        line.append(Component.literal(" " + mb(got) + " / " + mb(size) + " MB"));
                    }
                    report.accept(line.withStyle(ChatFormatting.GRAY));
                });
        if (!fit.ok()) {
            return new Outcome(false, Component.literal(fit.problem()).withStyle(ChatFormatting.RED));
        }
        Path target = fit.archive();

        Modpack.Result result = Modpack.install(gameDir, target, project.title(),
                project.title(), Side.CLIENT, counter(report, "worldpack.modpacks.progress",
                        project.title()));
        if (!result.ok()) {
            return new Outcome(false,
                    Component.literal(result.problem()).withStyle(ChatFormatting.RED));
        }
        // Remembered so the home page knows which modpack this pack is, for its categories and so
        // it is not recommended back to the person who already has it.
        Modpack.markSource(gameDir, result.packName(), "modrinth:" + project.slug(),
                fit.release() == null ? "" : fit.release().versionId());
        Component done = Component.translatable("worldpack.modpacks.done",
                result.packName(), result.fetched(), result.already())
                .withStyle(ChatFormatting.GREEN);
        if (fit.note() != null) {
            done = done.copy().append(Component.literal(" " + fit.note())
                    .withStyle(ChatFormatting.YELLOW));
        }
        return new Outcome(true, done);
    }
}
