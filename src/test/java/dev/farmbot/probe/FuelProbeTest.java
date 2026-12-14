package dev.farmbot.probe;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** TEMPORARY probe: dumps fuel-related data files of the MC jar to /tmp/out (CI only). */
class FuelProbeTest {
	@Test
	void dump() throws Exception {
		Path out = Path.of("/tmp/out");
		if (!Files.isDirectory(out)) {
			return;
		}
		StringBuilder sb = new StringBuilder();
		try {
			Class<?> c = Class.forName("net.minecraft.world.item.Items", false, getClass().getClassLoader());
			String loc = c.getProtectionDomain().getCodeSource().getLocation().toURI().getPath();
			sb.append("jar ").append(loc).append('\n');
			TreeSet<String> dirs = new TreeSet<>();
			try (ZipFile z = new ZipFile(loc)) {
				Enumeration<? extends ZipEntry> en = z.entries();
				while (en.hasMoreElements()) {
					ZipEntry e = en.nextElement();
					String n = e.getName();
					String[] parts = n.split("/");
					if (parts.length > 3 && parts[0].equals("data")) {
						dirs.add(parts[0] + "/" + parts[1] + "/" + parts[2]);
					}
					String low = n.toLowerCase();
					boolean nameHit = low.contains("fuel") || low.contains("cook") || low.contains("smelt") || low.contains("blast");
					boolean show = false;
					String text = null;
					if (n.endsWith(".json") && n.startsWith("data/") && !n.contains("/advancement")) {
						try (InputStream in = z.getInputStream(e)) {
							text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
						}
						show = text.contains("cooking_fuel") || text.contains("burn_time") || text.contains("speed_multiplier");
					}
					if (nameHit && !n.contains("/recipe/") && !n.endsWith(".class") && !n.contains("advancement")) {
						sb.append("NAME ").append(n).append('\n');
					}
					if (show && sb.length() < 400_000) {
						sb.append("FILE ").append(n).append('\n').append(text.length() > 3000 ? text.substring(0, 3000) : text).append("\n\n");
					}
					if (n.endsWith(".class")) {
						byte[] b;
						try (InputStream in = z.getInputStream(e)) {
							b = in.readAllBytes();
						}
						String raw = new String(b, StandardCharsets.ISO_8859_1);
						if (raw.contains("ContextIntProviders") || raw.contains("COOKING_FUEL")) {
							sb.append("CLASSREF ").append(n).append('\n');
						}
					}
					if ((n.contains("reduction_factor") || n.contains("speed_multiplier") || n.contains("fast_cooking")) && n.endsWith(".json")) {
						try (InputStream in = z.getInputStream(e)) {
							sb.append("FACTOR ").append(n).append('\n').append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append("\n\n");
						}
					}
					if (n.startsWith("data/minecraft/recipe/") && (n.contains("iron_ingot") || n.contains("cooked_beef")) && sb.length() < 400_000) {
						try (InputStream in = z.getInputStream(e)) {
							sb.append("RECIPE ").append(n).append('\n').append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append("\n\n");
						}
					}
				}
			}
			sb.append("DIRS\n");
			dirs.forEach(d -> sb.append(d).append('\n'));
		} catch (Throwable t) {
			sb.append("ERROR ").append(t);
		}
		Files.writeString(out.resolve("fuel-probe.txt"), sb.toString());
	}
}
