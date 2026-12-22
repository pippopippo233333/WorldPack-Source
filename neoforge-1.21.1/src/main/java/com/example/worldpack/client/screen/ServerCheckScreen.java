package com.example.worldpack.client.screen;

import com.example.worldpack.client.JoinFix;
import com.example.worldpack.client.ServerCheck;
import com.example.worldpack.core.JoinPlan;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Asks a server what it runs, and says what would have to change to join it.
 *
 * <p>The step that was missing. Everything else WorldPack does about servers begins with a
 * rejection, and a server only rejects over network channels - so the mods that actually break a
 * join, the ones that add blocks and items and no channel at all, got a green tick on the server
 * list and crashed the client four seconds after connecting. This screen is reachable <b>before</b>
 * pressing Join, which is the only moment at which any of it is cheap.
 *
 * <p>Almost nothing is decided here. {@link ServerCheck} turns the ping into a
 * {@link JoinPlan.Rejection}, that goes into {@link JoinFix} exactly as a real rejection would, and
 * {@link JoinFixScreen} takes over with the same tiers and the same buttons. A check that produced
 * its own private notion of what to do would be a second answer to a question already answered.
 */
public class ServerCheckScreen extends Screen {

    private final Screen parent;

    /**
     * Null when the button was pressed with no row selected.
     *
     * <p>Worth a screen that says so. A button that does nothing at all is indistinguishable from a
     * button that is broken.
     */
    @Nullable
    private final ServerData server;

    private static final int TOP = 22;
    private static final int LINE = 10;

    /** Written by the worker, read by the render thread. Never both at once. */
    private volatile String status = "";
    private volatile boolean asking;
    private volatile boolean answered;

    /**
     * True once the ping has come back with nothing to act on.
     *
     * <p>Which is when the loader's own list is worth offering, and not before. It is the worse
     * answer - see {@link #loaderToldUs()} - so it is not put in front of anybody while the better
     * one is still coming.
     */
    private volatile boolean pingGaveNothing;

    private final List<FormattedCharSequence> lines = new ArrayList<>();

    public ServerCheckScreen(Screen parent, @Nullable ServerData server) {
        super(Component.literal("WorldPack"));
        this.parent = parent;
        this.server = server;
    }

    /**
     * Whether anything is already on file about <b>this</b> server, for when the ping could not say.
     *
     * <h2>Where that knowledge comes from, and why the button no longer claims to know</h2>
     *
     * <p>It used to say "the loader told us", because there was only one way to have a note: being
     * refused by a loader, which names the mods that registered a required channel and nothing
     * else. There are two ways now. A server running WorldPack answers the hello with everything it
     * runs, so a join that <em>succeeded</em> can leave a complete note - better information than a
     * rejection carries, and on NeoForge the only information there is, because its status ping
     * answers with a mod count and no names.
     *
     * <p>The screen cannot tell which of the two it has, so it no longer says. What it can be sure
     * of is that the note is about the server whose name is on it.
     *
     * <p>Asked by address, not from the last thing that happened. The session-wide answer belongs to
     * whichever server produced it, and offering one server's missing mods while somebody is
     * looking at another is worse than offering nothing at all.
     */
    private boolean haveNotesOnThisServer() {
        return server != null && !JoinFix.knownFor(server.ip).isEmpty()
                && JoinFix.offerFor(server.ip).tier() != JoinPlan.Tier.NOTHING_TO_DO;
    }

    @Override
    protected void init() {
        lines.clear();
        for (Component paragraph : body()) {
            lines.addAll(this.font.split(paragraph, this.width - 60));
        }

        int y = Math.min(TOP + LINE + 6 + lines.size() * LINE + 10, this.height - 54);

        if (server != null && !asking && !answered) {
            addRenderableWidget(Button.builder(
                    Component.literal("Ask this server what it runs").withStyle(ChatFormatting.GREEN),
                    b -> ask()).bounds(this.width / 2 - 155, y, 310, 20).build());
        }

        if (answered && pingGaveNothing && haveNotesOnThisServer()) {
            addRenderableWidget(Button.builder(
                            Component.literal("Use what WorldPack already knows about this server")
                                    .withStyle(ChatFormatting.YELLOW),
                            b -> this.minecraft.setScreen(new JoinFixScreen(
                                    parent, JoinFix.offerFor(server.ip), server.ip)))
                    .bounds(this.width / 2 - 155, y + 24, 310, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                    .bounds(this.width / 2 - 155, y + 48, 310, 20).build());
            return;
        }

        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                .bounds(this.width / 2 - 155, y + 24, 310, 20).build());
    }

    /**
     * Runs the ping off the render thread and hands the result to {@link JoinFixScreen}.
     *
     * <p>A socket on the render thread is a frozen window, and a frozen window is indistinguishable
     * from a crash to the person looking at it. Same rule as the Modrinth download.
     */
    private void ask() {
        if (asking || server == null) return;
        asking = true;
        status = "Asking " + server.ip + "...";
        rebuild();

        Thread worker = new Thread(() -> {
            ServerCheck.Answer answer = ServerCheck.ask(server);
            JoinPlan.Rejection rejection = ServerCheck.compare(answer);
            this.minecraft.execute(() -> settle(answer, rejection));
        }, "worldpack-server-check");
        worker.setDaemon(true);
        worker.start();
    }

    private void settle(ServerCheck.Answer answer, JoinPlan.Rejection rejection) {
        if (this.minecraft.screen != this) return;
        asking = false;
        answered = true;

        // Unreachable counts. A server that will not answer a ping is exactly the case the
        // loader's list is the fallback for.
        pingGaveNothing = !answer.reachable() || !answer.modded();

        if (!answer.reachable()) {
            status = "That server did not answer. It may be offline.";
        } else if (!answer.modded()) {
            status = "That server did not send a mod list, so WorldPack cannot compare.";
        } else if (rejection.isEmpty()) {
            status = "Nothing needs to change - your mods and this server's agree ("
                    + answer.mods().size() + " mods there).";
        } else {
            // Replaced, not merged: a ping saw both directions at once and describes the
            // server as it stands, so anything an earlier round said about it is out of date by
            // definition. See JoinNotes.
            JoinFix.rememberComplete(server == null ? "" : server.ip, rejection);
            // And the versions with it, which is the one thing a ping knows that a rejection screen
            // does not. Without it a download takes the newest build of every missing mod, and the
            // newest build of a library is regularly not the one the server's mods were built
            // against - which is a crash at startup rather than a second rejection.
            JoinFix.rememberVersions(answer.mods());
            JoinPlan.Offer offer = JoinFix.offer();
            if (offer.tier() != JoinPlan.Tier.NOTHING_TO_DO) {
                this.minecraft.setScreen(JoinFixScreen.forRefusal(parent, offer,
                        server == null ? "" : server.ip));
                return;
            }
            status = "Your mods and this server's differ, but WorldPack has nothing to offer.";
        }
        rebuild();
    }

    private void rebuild() {
        if (this.minecraft == null) return;
        this.minecraft.execute(() -> {
            if (this.minecraft.screen == this) this.rebuildWidgets();
        });
    }

    // ------------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // Opaque, and for the same reason JoinFixScreen is: on 1.20.1 a Screen's render does not
        // clear the frame, so without this the server list stays underneath and the text smears.
        g.fill(0, 0, this.width, this.height, 0xFF101010);
        super.render(g, mouseX, mouseY, partial);

        g.drawCenteredString(this.font, Component.literal("Check this server before joining")
                .withStyle(ChatFormatting.GOLD), this.width / 2, TOP, 0xFFFFFF);

        int y = TOP + LINE + 6;
        for (FormattedCharSequence line : lines) {
            g.drawCenteredString(this.font, line, this.width / 2, y, 0xFFFFFF);
            y += LINE;
        }
    }

    private List<Component> body() {
        List<Component> out = new ArrayList<>();
        if (server == null) {
            out.add(Component.literal("Select a server in the list first, then press this again.")
                    .withStyle(ChatFormatting.YELLOW));
            return out;
        }
        out.add(Component.literal(server.name + "  (" + server.ip + ")")
                .withStyle(ChatFormatting.WHITE));

        if (!status.isEmpty()) {
            out.add(Component.literal(status).withStyle(ChatFormatting.YELLOW));
        }
        if (asking || answered) return out;

        out.add(Component.literal("The game will let you onto a server that is missing your mods, "
                + "and then crash when it tries to draw one of their items.")
                .withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("This asks the server for its mod list first - the same request "
                + "the server list makes on its own.").withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("Nothing is downloaded and nothing is changed by asking.")
                .withStyle(ChatFormatting.DARK_GRAY));
        return out;
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !asking;
    }
}
