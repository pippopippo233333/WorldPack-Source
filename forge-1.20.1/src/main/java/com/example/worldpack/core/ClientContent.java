package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Whether a jar has anything in it that a client would notice.
 *
 * <h2>The download that could not have helped</h2>
 *
 * <p>A server advertised {@code mr_villager_guards}. The client did not have it, was told so, found
 * it on Modrinth, installed it, restarted - and the guards still looked like skeletons, because
 * they are skeletons. That jar holds sixty files, every one of them under {@code data/}: no classes
 * and no {@code assets/}. It is a datapack with a {@code mods.toml} wrapped round it so that
 * dropping it in {@code mods/} works, and datapacks run on the server and nowhere else.
 *
 * <p>So the client was made to download something that could not change anything it sees, and the
 * one honest sentence about it - "you are missing this" - was true and useless. A server knows
 * which of its own jars are like this, because it has them; the client cannot know, because all it
 * ever receives is a name.
 *
 * <p>Hence this, on the server, over its own files. What is left is the list of mods whose absence a
 * player would actually notice.
 *
 * <h2>What counts</h2>
 *
 * <p>Classes, or {@code assets/}. Code can do anything, and {@code assets/} is where every model,
 * texture, sound and translation lives - a resource-only mod is still a mod a client wants. Anything
 * that has neither is content the server interprets on the client's behalf.
 *
 * <p>Read from the zip directory, so nothing is decompressed, and remembered per path: a busy server
 * answers this question once per jar rather than once per player.
 */
public final class ClientContent {

    private ClientContent() {
    }

    private static final Map<String, Boolean> SEEN = new ConcurrentHashMap<>();

    /**
     * @return true when this jar carries code or assets, and true as well when it cannot be read -
     *         a jar nobody can open is not a jar to quietly leave out of a list of what somebody is
     *         missing
     */
    public static boolean affectsClient(Path jar) {
        if (jar == null) return true;
        String key = jar.toAbsolutePath().toString();
        Boolean known = SEEN.get(key);
        if (known != null) return known;

        boolean answer = look(jar);
        SEEN.put(key, answer);
        return answer;
    }

    private static boolean look(Path jar) {
        if (!Files.isRegularFile(jar)) return true;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.endsWith(".class") || name.startsWith("assets/")) return true;
            }
            return false;
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not look inside {}: {}", jar, e.toString());
            return true;
        }
    }
}
