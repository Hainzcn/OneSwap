package com.oneswap.gui;

import com.google.gson.JsonParser;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.Cue;
import com.oneswap.core.ThreatAwareness.Flight;
import com.oneswap.core.ThreatAwareness.Impact;
import com.oneswap.core.ThreatAwareness.Phase;
import com.oneswap.core.ThreatSource;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.client.texture.SpriteOpener;
import net.minecraft.client.texture.atlas.AtlasLoader;
import net.minecraft.client.texture.atlas.AtlasSourceManager;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.resource.DirectoryResourcePack;
import net.minecraft.resource.LifecycledResourceManagerImpl;
import net.minecraft.resource.ResourcePackInfo;
import net.minecraft.resource.ResourcePackSource;
import net.minecraft.resource.ResourceType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.oneswap.gui.ThreatArcsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ThreatHeadsTest {
    private static final ThreatSource CHARGED = new ThreatSource(SHOOTER, 5, Identifier.ofVanilla("creeper"),
            "charged_creeper", null);

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void vanillaLoadsBothSheetsAndEveryIndexedVariant() throws IOException {
        AtlasSourceManager.bootstrap();
        var root = Path.of("src/main/resources");
        var info = new ResourcePackInfo("oneswap", Text.literal("OneSwap"), ResourcePackSource.BUILTIN, Optional.empty());
        var pack = new DirectoryResourcePack(info, root);
        var sizes = new HashMap<String, String>();
        try (var manager = new LifecycledResourceManagerImpl(ResourceType.CLIENT_RESOURCES, List.of(pack))) {
            var opener = SpriteOpener.create(Set.of());
            for (var sprite : AtlasLoader.of(manager, Identifier.ofVanilla("gui")).loadSources(manager)) {
                try (var contents = sprite.load(opener)) {
                    assertNotNull(contents);
                    if (!contents.getId().getNamespace().equals("oneswap")) continue;
                    assertNull(sizes.put(contents.getId().toString(), contents.getWidth() + "x" + contents.getHeight()));
                }
            }
        }
        var index = JsonParser.parseString(Files.readString(root.resolve("assets/oneswap/mob_heads.json"))).getAsJsonObject();
        assertEquals(91, index.size());
        var indexed = new HashSet<String>();
        for (var entity : index.entrySet()) {
            for (var series : List.of("8x8", "16x16")) {
                var face = entity.getValue().getAsJsonObject().getAsJsonObject(series);
                var expected = face.get("width").getAsString() + "x" + face.get("height").getAsString();
                String sprite = face.get("sprite").getAsString();
                assertEquals(expected, sizes.get(sprite), sprite);
                indexed.add(sprite);
                if (face.has("variants")) {
                    for (var variant : face.getAsJsonObject("variants").entrySet()) {
                        var id = variant.getValue().getAsString();
                        assertEquals(expected, sizes.get(id), id);
                        indexed.add(id);
                    }
                }
            }
        }
        assertEquals(383, sizes.size());
        assertEquals(indexed, sizes.keySet());
    }

    @Test
    void builtinVariantsPlayerSkinMissingAndNonSquareFaces() {
        var normal = ThreatHeads.place(source("creeper"), 0, -1, 600, 400);
        var charged = ThreatHeads.place(CHARGED, 0, 0x5547ABCD, 600, 400);
        assertEquals("oneswap:mob_heads/creeper", normal.sprite().toString());
        assertEquals("oneswap:mob_heads/creeper/charged", charged.sprite().toString());
        assertEquals(0x55FFFFFF, charged.color());
        assertEquals("oneswap:mob_heads/parched", ThreatHeads.place(source("parched"), 0, -1, 600, 400).sprite().toString());
        var wide = ThreatHeads.place(source("zombie_nautilus"), 0, -1, 600, 400);
        assertEquals(8, wide.width());
        assertEquals(6, wide.height());
        assertEquals(200, wide.bounds().y());
        var tall = ThreatHeads.place(source("camel_husk"), Math.PI / 2, -1, 600, 400);
        assertEquals(6, tall.width());
        assertEquals(8, tall.height());
        assertEquals(300, tall.bounds().x());
        var skin = DefaultSkinHelper.getSkinTextures(SHOOTER);
        var player = new ThreatSource(SHOOTER, 5, Identifier.ofVanilla("player"), "", skin);
        assertSame(skin, ThreatHeads.place(player, 0, -1, 600, 400).skin());
        assertNull(ThreatHeads.place(null, 0, -1, 600, 400));
        assertNull(ThreatHeads.place(source("unlisted"), 0, -1, 600, 400));
        assertNull(ThreatHeads.place(CHARGED, 0, 0x00ffffff, 600, 400));
        assertNull(ThreatHeads.place(CHARGED, 0, -1, 100, 100));
    }

    @Test
    void evenAtPeakCornersStayInsideTheInnerArcInEveryDirection() {
        for (int side : new int[]{110, 180, 241, 270, 361, 480, 541, 1080}) {
            for (int degree = -180; degree < 180; degree++) {
                double angle = Math.toRadians(degree);
                var head = ThreatHeads.place(CHARGED, angle, -1, side + 120, side);
                double dx = head.bounds().x() - (side + 120) / 2;
                double dy = head.bounds().y() - side / 2;
                double radius = ThreatArcs.innerRadius(side);
                double peakHalfWidth = 0.75 * Math.clamp(side / 140.0, 2, 3);
                assertTrue(Math.hypot(Math.abs(dx) + 4, Math.abs(dy) + 4) < radius - peakHalfWidth - 1);
                assertTrue(Math.abs(Math.hypot(dx, dy) - (radius - 10)) < 0.71);
                assertTrue(Math.abs(ThreatArcs.delta(Math.atan2(dy, dx) - angle)) < ThreatArcs.SPAN / 2);
            }
        }
    }

    private static List<ThreatHeads.Head> render(ThreatArcs.Plan plan, HudLayout layout, int side) {
        var heads = new ArrayList<ThreatHeads.Head>();
        ThreatHeads.submit(layout, plan.inner(), side, side, heads::add);
        layout.render();
        return heads;
    }

    @Test
    void onlySelectedInnerSourceGetsAPortraitAndExistingMarkersKeepTheirSpace() {
        var next = new Cue(CHARGED, FRONT, FRONT, 20, -100, -100, -100, Charge.UNKNOWN);
        var older = shot(1, null, Phase.DIRECT, 8, FRONT);
        var plan = frame(new ThreatMotion(), 0, List.of(next), older);
        assertSame(older.source(), plan.waves().getFirst().source());
        assertSame(CHARGED, plan.inner().getFirst().source());
        var layout = new HudLayout();
        var heads = render(plan, layout, 240);
        assertEquals(1, heads.size());
        var head = heads.getFirst();
        assertEquals("oneswap:mob_heads/creeper/charged", head.sprite().toString());
        layout.add(SHOOTER, HudLayout.Layer.NORMAL, 0, List.of(head.bounds()), () -> {});
        assertTrue(render(plan, layout, 240).isEmpty());
        var unknown = new Flight(new UUID(2, 1), 2, Kind.ARROW, null, null, FRONT, Phase.DIRECT, 18, 20);
        var far = frame(new ThreatMotion(), 0, List.of(next), unknown);
        assertEquals(1, far.inner().size());
        assertTrue(render(far, layout, 240).isEmpty());
    }

    @Test
    void explosionRetainsTheChargedFaceWithoutBouncingOrColorTint() {
        var motion = new ThreatMotion();
        var impact = new Impact(CHARGED, FRONT, 20);
        var layout = new HudLayout();
        var heads = new ArrayList<ThreatHeads.Head>();
        for (int t : List.of(0, 32, 104, 500)) {
            var p = motion.sample(1, 20 + t / 50, 0, t, d -> Math.atan2(d.z, d.x), Vec3d.ZERO,
                    List.of(), List.of(), List.of(impact));
            heads.add(render(p, layout, 240).getFirst());
        }
        assertEquals(heads.getFirst(), heads.get(1));
        assertEquals(heads.getFirst().bounds(), heads.getLast().bounds());
        assertEquals(0x73ffffff, heads.getLast().color());
    }
}
