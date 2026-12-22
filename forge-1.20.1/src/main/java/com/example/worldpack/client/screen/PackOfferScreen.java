package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.PackShareClient;
import com.example.worldpack.core.PackShare;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * A server has offered its pack file. What is in it, and whether to take it.
 *
 * <h2>The mod list is the screen</h2>
 *
 * <p>This is the one place in WorldPack where accepting means letting a server put executable code
 * on the machine, and the argument for allowing it at all was that the file can be <em>looked at</em>
 * — so the list of every mod inside is the body of this screen, not a count and not a summary. It
 * arrived as text, before any byte of the archive was requested, which is what makes reading it
 * before deciding possible rather than theoretical.
 *
 * <h2>Two presses, and the second one is blunter</h2>
 *
 * <p>The same shape {@link JoinFixScreen} uses for a Modrinth download, with the warning turned up,
 * because this is the more dangerous of the two: there, the server names files and Modrinth supplies
 * them; here the server supplies them. One press is a decision, two presses is a decision somebody
 * meant, and the second warning names the server as the source in so many words.
 *
 * <h2>And it still is not installed</h2>
 *
 * <p>What this produces is a file in {@code exports/}. Nothing is enabled, nothing is unpacked into
 * {@code mods/}, and it becomes a pack only by going through the ordinary import — the same screen a
 * file from a friend goes through, which lists everything it would add before it adds any of it.
 */
public class PackOfferScreen extends Screen {

    private final Screen parent;

    private static final int TOP = 18;
    private static final int LINE = 10;

    /** How many mod names to print before saying "and N more". A wall of text is not a list. */
    private static final int NAMES_SHOWN = 40;

    private int confirmations;
    private final List<FormattedCharSequence> lines = new ArrayList<>();

    public PackOfferScreen(Screen parent) {
        super(Component.literal("WorldPack"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        lines.clear();
        for (Component paragraph : body()) {
            lines.addAll(this.font.split(paragraph, this.width - 40));
        }

        int y = Math.min(TOP + LINE + 6 + lines.size() * LINE + 8, this.height - 54);

        PackShare.Offer offer = PackShareClient.offer();
        boolean canTake = !offer.isEmpty() && !PackShareClient.receiving()
                && PackShareClient.finished() == null;

        if (canTake) {
            addRenderableWidget(Button.builder(takeLabel(), b -> take())
                    .bounds(this.width / 2 - 155, y, 310, 20).build());
        }

        addRenderableWidget(Button.builder(
                        Component.literal(PackShareClient.receiving() ? "Stop" : "Back"),
                        b -> onClose())
                .bounds(this.width / 2 - 155, y + 24, 310, 20).build());
    }

    private Component takeLabel() {
        if (confirmations == 0) {
            return Component.literal("Download this pack file ("
                    + PackShareClient.offer().megabytes() + " MB)");
        }
        return Component.literal("I understand - take the file from this server")
                .withStyle(ChatFormatting.RED);
    }

    private void take() {
        if (confirmations == 0) {
            // The first press changes only what the button says and how blunt the warning is.
            // Nothing is asked for and nothing is written.
            confirmations = 1;
            this.rebuildWidgets();
            return;
        }
        PackShareClient.accept(WorldPackMod.gameDir());
        this.rebuildWidgets();
    }

    // ------------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // Opaque for the same reason JoinFixScreen is: on 1.20.1 a Screen's render does not clear
        // the frame, so without this whatever was behind it stays and the text smears.
        g.fill(0, 0, this.width, this.height, 0xFF101010);
        super.render(g, mouseX, mouseY, partial);

        g.drawCenteredString(this.font, Component.literal("A pack file from this server")
                .withStyle(ChatFormatting.GOLD), this.width / 2, TOP, 0xFFFFFF);

        int y = TOP + LINE + 6;
        for (FormattedCharSequence line : lines) {
            g.drawCenteredString(this.font, line, this.width / 2, y, 0xFFFFFF);
            y += LINE;
        }
    }

    @Override
    public void tick() {
        // Redrawn from the transfer's own state rather than pushed to from the network thread:
        // chunks arrive faster than a screen needs to change, and rebuilding on each one would be
        // a widget rebuild several times a second.
        if (PackShareClient.receiving() || PackShareClient.finished() != null) {
            this.rebuildWidgets();
        }
    }

    private List<Component> body() {
        List<Component> out = new ArrayList<>();

        String done = PackShareClient.finished();
        if (done != null) {
            boolean kept = PackShareClient.landed() != null;
            out.add(Component.literal(done)
                    .withStyle(kept ? ChatFormatting.GREEN : ChatFormatting.RED));
            if (kept) {
                out.add(Component.literal("Nothing has been enabled. The import screen lists every "
                        + "mod before it adds any of them.").withStyle(ChatFormatting.GRAY));
            }
            return out;
        }

        if (PackShareClient.receiving()) {
            out.add(Component.literal("Downloading... "
                            + Math.round(PackShareClient.progress() * 100) + "%")
                    .withStyle(ChatFormatting.YELLOW));
            out.add(Component.literal("Leaving this screen stops it and keeps nothing.")
                    .withStyle(ChatFormatting.GRAY));
            return out;
        }

        PackShare.Offer offer = PackShareClient.offer();
        if (offer.isEmpty()) {
            String why = PackShareClient.problem();
            out.add(Component.literal(why.isBlank()
                            ? "This server has no pack file to give you." : why)
                    .withStyle(ChatFormatting.GRAY));
            return out;
        }

        out.add(Component.literal(offer.name() + "  -  " + offer.megabytes() + " MB, "
                        + offer.modIds().size() + " mod(s)"
                        + (offer.worlds() > 0 ? ", " + offer.worlds() + " world(s)" : ""))
                .withStyle(ChatFormatting.WHITE));

        // The whole reason this is a file transfer rather than a list of things to install.
        List<String> ids = offer.modIds();
        if (!ids.isEmpty()) {
            String names = String.join(", ", ids.subList(0, Math.min(NAMES_SHOWN, ids.size())));
            if (ids.size() > NAMES_SHOWN) names = names + ", and " + (ids.size() - NAMES_SHOWN)
                    + " more";
            out.add(Component.literal(names).withStyle(ChatFormatting.GRAY));
        }

        if (confirmations == 0) {
            out.add(Component.literal("The file is saved to exports/. Nothing is installed until "
                    + "you import it.").withStyle(ChatFormatting.GRAY));
            return out;
        }

        out.add(Component.literal("Read this before you press again.")
                .withStyle(ChatFormatting.RED));
        out.add(Component.literal("These bytes come from the server itself, not from Modrinth. "
                + "Nobody else has checked them.").withStyle(ChatFormatting.RED));
        out.add(Component.literal("Mods are programs. They run with full access to your computer.")
                .withStyle(ChatFormatting.RED));
        out.add(Component.literal("Only take a pack file from a server you would trust with that.")
                .withStyle(ChatFormatting.YELLOW));
        out.add(Component.literal("What arrives is checked against the hash offered above, and "
                + "deleted if it does not match.").withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("It lands in exports/ as a file. Nothing is enabled and nothing "
                + "reaches mods/ until you import it.").withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("WorldPack's authors are not responsible for mods you choose to "
                + "install.").withStyle(ChatFormatting.DARK_GRAY));
        return out;
    }

    @Override
    public void onClose() {
        PackShareClient.cancel();
        this.minecraft.setScreen(parent);
    }
}
