
package com.example.particleform;

import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.BowItem;
import net.minecraft.item.CrossbowItem;
import net.minecraft.util.Hand;
import net.minecraft.util.Arm;
import net.minecraft.util.math.RotationAxis;
import com.example.particleform.mixin.SpriteContentsAccessor;
import net.minecraft.item.TridentItem;
import net.minecraft.item.SwordItem;
import net.minecraft.item.RangedWeaponItem;
import net.minecraft.item.MiningToolItem;
import net.minecraft.item.MaceItem;
import net.minecraft.item.Items;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.state.property.Properties;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Entity;
import net.minecraft.client.texture.SpriteContents;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.OverlayTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.Direction;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.component.type.DyedColorComponent;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.passive.SheepEntity;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.item.ArmorMaterial;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

/** A swarm of cube "particles" that morphs between your body and a real block. Crouch in Swarm form to become a block. */
public final class ParticleSwarm {
	public enum Form {
		HUMAN("Human form"), SWARM("Swarm form"), CUBE("Block form"), DISGUISE("Disguised");

		final String label;
		Form(String label) { this.label = label; }
		/** G goes Human, Swarm, Block, then back to Human. */
		Form next() { return this == HUMAN ? SWARM : this == SWARM ? CUBE : HUMAN; }
	}

	/** The one swarm in the game (used by the hand mixin). */
	public static ParticleSwarm instance;

	/** True while you are a block: the mixin makes your hitbox 1x1x1. */
	public static volatile boolean blockHitbox;
	public static volatile java.util.UUID hitboxPlayer;
	/** The size of that hitbox: 1 x 1 as a block, or the size of the mob you have become. */
	public static volatile float hitboxWidth = 1f, hitboxHeight = 1f;

	// ---- tuning ----
	private static final int MAX = Template.CAP;
	private static final float DAMP = 0.45f;     // velocity kept each tick
	private static final float STIFF = 0.32f;    // pull towards target
	private static final int SETTLE_TICKS = 16;  // time before a disguise turns into the real block
	private static final int RETURN_TICKS = 28;  // length of the whole change back to human
	private static final int REVEAL_TICKS = 13;  // your normal body shows when this many of those ticks are left
	private static final int APPEAR_TICKS = 22;  // length of the ripple when you first turn into pixels
	private static final int MELT_DELAY = 30;    // ticks of crouching as a block before you melt into a puddle
	private static final int GRID = 16;          // particles along one cube edge
	private static final int CUBE_POINTS = 6 * GRID * GRID;
	private static final int BLOCK_STEPS = 5;     // each block takes 1/5 (20%) of your pixels; the 5th recalls everything

	private final double[] x = new double[MAX], y = new double[MAX], z = new double[MAX];
	private final double[] ox = new double[MAX], oy = new double[MAX], oz = new double[MAX];
	private final double[] tx = new double[MAX], ty = new double[MAX], tz = new double[MAX];
	private final float[] vx = new float[MAX], vy = new float[MAX], vz = new float[MAX];
	private final float[] r = new float[MAX], g = new float[MAX], b = new float[MAX];
	private final float[] sz = new float[MAX], tsz = new float[MAX];

	private final java.util.Random rng = new java.util.Random();
	/** Surface points of a one-block cube (pixel units, centred), ordered bottom to top. */
	private final float[][] cubePoints = makeCubePoints();

	private Form form = Form.HUMAN;
	/** What you actually look like this tick: Swarm form while crouching counts as DISGUISE (a block). */
	private Form eff = Form.HUMAN;
	private int crouchTicks;
	private int active;
	private boolean haveForm;
	private Template body, block;
	private int[] bodyOrder, blockOrder;
	private Identifier bodySkin;
	private boolean bodySlim;
	private BlockState disguise, sampled;
	private BlockPos cell;
	private int settle, returning, retryCooldown;
	private int appearing;      // ticks left of the ripple after leaving human form
	private boolean acting;     // swinging, aiming or throwing: the arms must keep up
	private double lastX, lastY, lastZ;
	private boolean hasLast;
	private float light = 1f;
	private int age;
	private float melt; // 0 = solid shape, 1 = fully melted puddle
	private volatile boolean grantedFlight;
	private int boatTicks; // above 0 while Swarm form is a boat
	private double waterY = Double.NaN; // height of the water surface by the boat, if there is one
	/** Boat shape: x (side), y (up), z (forward) in pixel units, then red, green, blue. */
	private final float[][] boatPoints = makeBoatPoints();

	// ---- block left behind (J) ----
	private final java.util.List<BlockState> anchorStates = new java.util.ArrayList<>(); // blocks left behind, in order
	private final java.util.List<BlockPos> anchorPositions = new java.util.ArrayList<>();
	/** Per block: [0] = 0 waiting for you to step away, 1 placing, 2 a real solid block in the world, 3 visual only. */
	private final java.util.List<int[]> anchorSolid = new java.util.ArrayList<>();
	private static final int SLAM_TICKS = 28;
	private int slamTimer;               // ticks left of the scatter after a ground slam
	private float fallStretch;           // 0 = normal, 1 = pixels fully trailing behind during a fall
	/** Colour of each skin pixel with your armour painted over it. */
	private final float[] wornR = new float[MAX], wornG = new float[MAX], wornB = new float[MAX];
	private final java.util.Map<Identifier, java.util.Optional<NativeImage>> armorImages = new java.util.HashMap<>();

	// ---- arrow and trident trails ----
	private static final int MAX_TRAIL = 1500;
	private static final int TRAIL_LIFE = 30;     // ticks a trail pixel lasts
	/** Each entry: x, y, z, red, green, blue, ticks left. */
	private final java.util.ArrayDeque<double[]> trail = new java.util.ArrayDeque<>();
	private static final Identifier WHITE_ID = Identifier.of("particleform", "white");
	private boolean whiteReady;

	// ---- pixel copies (N) ----
	private static final int MAX_COPIES = 5;
	private static final class Copy {
		double[] x, y, z;
		float[] r, g, b, size;
		int n;
		int cooldown;   // ticks until this pet can hit again
	}
	private final java.util.List<Copy> copies = new java.util.ArrayList<>();
	private boolean nWas;

	private int stillTicks;              // how long you have stood still (used by the idle drift)
	// ---- hit and death effects, fire and cold, drips, idle drift, glow, size and the pixel bridge ----
	private final boolean[] glowing = new boolean[MAX];
	private boolean dyingNow, burningNow, coldNow;
	private double deathY;
	private int prevHurt, idleAge, sizeStage;
	private float idle, wet;
	private double bridgeY = Double.NaN;
	private final java.util.ArrayList<double[]> flyers = new java.util.ArrayList<>(); // pixels flying from your body to the bridge
	private final int[] borrowed = new int[MAX];   // ticks a pixel is away from your body, building the bridge
	private boolean sizeWas;
	private boolean powerJumped;         // a jumping mob only gets its big jump once per jump

	// ---- turning into a mob (M) ----
	private boolean mimicActive;         // you look like a pixelated mob
	private int mimicId = -1;            // the mob your pixels first wrap around
	private int mimicTicks;              // ticks left of that wrapping before you take its shape
	private float mimicW, mimicH;        // the mob's size
	private final float[] mimicR = new float[MAX], mimicG = new float[MAX], mimicB = new float[MAX];
	private EntityType<?> mimicType;      // what you have become
	private int mimicSwing;              // ticks left of the attack swing
	private int mimicSoundTimer;         // ticks until the mob makes a noise
	private boolean atkWas;              // left click was held last tick
	private Entity mimicEntity;          // a spare copy of the mob, used to read its real model
	private Identifier mimicTex;         // the mob's real texture
	private boolean mimicGeneric;        // a guessed shape built from the mob's size, with colours from all of its texture
	private MobModel mimicModel;         // mobs I know the shape of get that shape; other mobs get a box
	private boolean mWas;
	private boolean wantBaby;            // U: the next mob you copy comes out as a baby
	private boolean uWas;
	private boolean mimicBaby;           // the mob you are now is a baby

	// ---- survival flight: 15 seconds of flight uses up your pixels, 5 seconds brings them back ----
	private static final int FLIGHT_TICKS = 300;
	private static final int REGEN_TICKS = 100;
	private float flightLoss;            // 0 = all pixels, 1 = none left
	private boolean flightExhausted;     // out of pixels: no flying until they are all back
	private long lossStamp = -1;
	/** Pixels left in the air behind you while you fly. Each entry: x, y, z, red, green, blue, age, delay before it flies back. */
	private final java.util.ArrayDeque<double[]> flightTrail = new java.util.ArrayDeque<>();
	private static final int MAX_FLIGHT_TRAIL = 900;

	// ---- pixel moves: R burst, X spear, Z storm, C mine, Y grab ----
	private static final int BURST_TICKS = 18, SPEAR_TICKS = 20, STORM_TICKS = 60, GRAB_TICKS = 40, MAX_MINES = 3;
	private static final double SPEAR_RANGE = 10.0, GRAB_RANGE = 12.0;
	private static final int[] MOVE_KEYS = {
		GLFW.GLFW_KEY_R, GLFW.GLFW_KEY_X, GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_Y};
	private final boolean[] moveWas = new boolean[MOVE_KEYS.length];

	// ---- real pixels: moves use up your own pixels. Shield (hold I), squeeze (hold O), wheel (hold P), regrow (hold [) ----
	/** Share of ALL your pixels a move needs to have free, in the order of MOVE_KEYS: burst, spear, storm, mine, grab. */
	private static final float[] MOVE_NEED = {0.20f, 0.19f, 0.30f, 0.12f, 0.10f};
	private static final float MINE_PIXELS = 0.12f;      // pixels each mine holds (taken from your feet)
	private static final float COPY_PIXELS = 0.10f;      // pixels each copy holds
	private static final float ARM_SHARE = 0.25f;        // your arms are about a quarter of your pixels
	private static final float SQUEEZE_HOLD = 0.12f;      // pixels away while you squeeze, back the moment you let go
	private static final float SHIELD_SHARE = 0.6f;       // the wall is made of up to 60% of your pixels, and nothing else is spent
	private static final float REGEN_SLOW = 0.0004f, REGEN_CHANNEL = 0.004f;
	private static final int MAX_SUCK = 2500;
	/** Hold this to pull your lost pixels back in. Change this line (and the name) to use another key. */
	private static final int REGEN_KEY = GLFW.GLFW_KEY_LEFT_BRACKET;
	private static final String REGEN_KEY_NAME = "[";
	/** The wheel holds the moves that hurt: burst, spear, storm, mine. */
	private static final int[] WHEEL_MOVES = {0, 1, 2, 3};
	/** The key you hold to open the move wheel. Change this one line to use another key, and WHEEL_KEY_NAME to match. */
	private static final int WHEEL_KEY = GLFW.GLFW_KEY_P;
	private static final String WHEEL_KEY_NAME = "P";
	/** The key that opens the Pixel Morph menu. Change this line (and the name) to use another key. */
	private static final int MENU_KEY = GLFW.GLFW_KEY_RIGHT_SHIFT;
	private static final String MENU_KEY_NAME = "Right Shift";
	/** A key "pressed" by a menu button: queued by the click, then held down for exactly one tick. */
	private static int queuedKey, tapKey;
	private boolean menuWas;
	private static final String[] MOVE_NAMES = {"Burst", "Spear", "Storm", "Mine", "Grab"};
	// ---- nanobots you send away and steer with your crosshair ( , then hold ' to attack) and the automatic defence ( . )
	private static final int BOTS_KEY = GLFW.GLFW_KEY_COMMA, DEFENCE_KEY = GLFW.GLFW_KEY_PERIOD, ATTACK_KEY = GLFW.GLFW_KEY_APOSTROPHE;
	private static final float BOTS_SHARE = 0.15f;       // how much of your pixels the nanobots take
	private static final int BOTS_COUNT = 260;
	private static final double CLOUD_RANGE = 24.0;      // how far you can send them
	private static final float BITE_DAMAGE = 3f;         // nanobots, every half second
	private boolean cloudOut;                            // true while the nanobots are away
	private int cloudAge;
	private boolean cloudAttack, botsWas;
	private Vec3d cloudAt;                               // the middle of the cloud
	private final double[][] cp = new double[BOTS_COUNT][3], cOld = new double[BOTS_COUNT][3], cv = new double[BOTS_COUNT][3];
	private final float[][] cc = new float[BOTS_COUNT][3];
	/** Pixels you lose each time the defence blocks a hit: 0.06 is 6%. Nothing drains while you are not being hit. */
	private static final float DEFENCE_HIT_COST = 0.06f;
	private static final int SAME_HIT_TICKS = 10; // one attacker is only charged once in this many ticks
	private final java.util.HashMap<Integer, Integer> chargedAt = new java.util.HashMap<>();
	private static final float GUARD_SHARE = 0.08f;      // pixels in each wall while it is out of your body
	private static final int GUARD_BOTS = 130, MAX_GUARDS = 4, RING_BOTS = 28;
	private static final int GUARD_STAY = 18, GUARD_BACK = 14; // ticks at the wall, then ticks flying home
	private boolean defenceOn, defenceWas;
	private int defenceAge;
	private final java.util.ArrayList<Guard> guards = new java.util.ArrayList<>();
	/** Set while the defence can block (read by the damage hook on the world's side). */
	private static volatile java.util.UUID guardPlayer;
	/** Blocked attacks: x, y, z it came from, then the attacker's id. */
	private static final java.util.concurrent.ConcurrentLinkedQueue<double[]> guardHits = new java.util.concurrent.ConcurrentLinkedQueue<>();

	/** One wall of nanobots. Positions are measured from your feet, so the wall moves with you. */
	private static final class Guard {
		Vec3d dir;
		int age;
		final double[][] at = new double[GUARD_BOTS][3], old = new double[GUARD_BOTS][3], home = new double[GUARD_BOTS][3];
		final float[][] colour = new float[GUARD_BOTS][3];
	}
	/** Pixels that are gone until you get them back: from the whole body, from your feet, from your hands. 0 to 1 each. */
	private float spentBody, spentFeet, spentArms;
	/** Pixels away because a move is running right now. They are back the moment it stops. */
	private float holdBody, holdArms;
	/** Pixels flying back to you after K. They still count as gone until they arrive. */
	private float pendingReturn;
	private float heartLoss;                 // fewer hearts, fewer pixels
	private float lostRandom, lostFeet, lostArms; // what the drawing hides
	private int regenDelay;                  // ticks before pixels start to grow back by themselves
	private boolean regenOn, regenWas, freeMode;
	/** Pixels flying to you. Each entry: x, y, z, speed x, y, z, red, green, blue, age, pixels it gives back, kind (0 stolen, 1 returning, 2 just for show). */
	private final java.util.ArrayDeque<double[]> suck = new java.util.ArrayDeque<>();
	/** Mobs that died near you, filled by the world's side: x, y, z, width, height, pixels to steal. */
	private static final java.util.concurrent.ConcurrentLinkedQueue<double[]> deaths = new java.util.concurrent.ConcurrentLinkedQueue<>();
	public static volatile java.util.UUID stealPlayer;
	private boolean shieldOn, squeezeOn, shieldWas, squeezeWas, wheelWas;
	private int shieldAge, squeezeAge, squeezePass;
	private int shieldSlots;                 // how many pixels in every 20 are in the wall (0 to 12)
	private final java.util.concurrent.ConcurrentLinkedQueue<double[]> shieldHits = new java.util.concurrent.ConcurrentLinkedQueue<>();
	private final int[] moveCooldown = new int[MOVE_KEYS.length];
	private int burstTicks, spearTicks, stormTicks, grabTicks;
	private int grabId = -1;
	private Vec3d spearStart, spearEnd;
	private net.minecraft.world.World movesWorld;
	private float flyView;                  // 0 to 1: fades the first-person flying effect in and out
	private double flyPhase, flyRate, flyMoving; // how far the rushing pixels have travelled, and how fast
	private static final class Mine {
		Vec3d pos;
		int age;
		final float[][] colors = new float[90][];
	}
	private final java.util.List<Mine> mines = new java.util.ArrayList<>();
	/** Loose pixels from explosions. Each entry: x, y, z, speed x, y, z, red, green, blue, ticks left. */
	private final java.util.ArrayDeque<double[]> debris = new java.util.ArrayDeque<>();
	private static final int MAX_DEBRIS = 2500;

	/**
	 * A mob's body parts in model pixels (x sideways, y down, z backwards, feet at y = 24). Each part is:
	 * x0, y0, z0, x1, y1, z1, texture u, texture v, texture box width, height, depth,
	 * swing (+1 / -1 for a leg or arm that swings, 0 for none), pivot y, pivot z, fixed angle in radians.
	 */
	private static final class MobModel {
		final double[][] parts;
		final double[] cum;
		final double total;

		MobModel(double[][] parts) {
			this.parts = parts;
			this.cum = new double[parts.length];
			double sum = 0;
			for (int k = 0; k < parts.length; k++) {
				double[] q = parts[k];
				double sx = q[3] - q[0], sy = q[4] - q[1], sz = q[5] - q[2];
				sum += 2 * (sx * sy + sx * sz + sy * sz);
				cum[k] = sum;
			}
			this.total = sum;
		}

		/** Which part a particle belongs to, in proportion to the part's surface area. */
		int part(int i) {
			double t = ((i * 0.414214) % 1.0) * total;
			for (int k = 0; k < cum.length; k++) if (t < cum[k]) return k;
			return cum.length - 1;
		}
	}

	private static final MobModel PIG = new MobModel(new double[][] {
		{-4, 8, -14, 4, 16, -6, 0, 0, 8, 8, 8, 0, 0, 0, 0},       // head
		{-2, 12, -15, 2, 15, -14, 16, 16, 4, 3, 1, 0, 0, 0, 0},   // snout
		{-5, 10, -8, 5, 18, 8, 28, 8, 10, 16, 8, 0, 0, 0, 0},     // body
		{-5, 18, 5, -1, 24, 9, 0, 16, 4, 6, 4, 1, 18, 7, 0},      // back legs
		{1, 18, 5, 5, 24, 9, 0, 16, 4, 6, 4, -1, 18, 7, 0},
		{-5, 18, -7, -1, 24, -3, 0, 16, 4, 6, 4, -1, 18, -5, 0},  // front legs
		{1, 18, -7, 5, 24, -3, 0, 16, 4, 6, 4, 1, 18, -5, 0}
	});

	private static final MobModel COW = new MobModel(new double[][] {
		{-4, 0, -14, 4, 8, -8, 0, 0, 8, 8, 6, 0, 0, 0, 0},        // head
		{-6, 2, -8, 6, 12, 10, 18, 4, 12, 18, 10, 0, 0, 0, 0},    // body
		{-6, 12, 5, -2, 24, 9, 0, 16, 4, 12, 4, 1, 12, 7, 0},     // back legs
		{2, 12, 5, 6, 24, 9, 0, 16, 4, 12, 4, -1, 12, 7, 0},
		{-6, 12, -8, -2, 24, -4, 0, 16, 4, 12, 4, -1, 12, -6, 0}, // front legs
		{2, 12, -8, 6, 24, -4, 0, 16, 4, 12, 4, 1, 12, -6, 0}
	});

	private static final MobModel CREEPER = new MobModel(new double[][] {
		{-4, -2, -4, 4, 6, 4, 0, 0, 8, 8, 8, 0, 0, 0, 0},         // head
		{-4, 6, -2, 4, 18, 2, 16, 16, 8, 12, 4, 0, 0, 0, 0},      // body
		{-4, 18, 2, 0, 24, 6, 0, 16, 4, 6, 4, 1, 18, 4, 0},       // back feet
		{0, 18, 2, 4, 24, 6, 0, 16, 4, 6, 4, -1, 18, 4, 0},
		{-4, 18, -6, 0, 24, -2, 0, 16, 4, 6, 4, -1, 18, -4, 0},   // front feet
		{0, 18, -6, 4, 24, -2, 0, 16, 4, 6, 4, 1, 18, -4, 0}
	});

	/** Zombies and husks: arms held straight out in front. */
	private static final MobModel ZOMBIE = new MobModel(new double[][] {
		{-4, -8, -4, 4, 0, 4, 0, 0, 8, 8, 8, 0, 0, 0, 0},         // head
		{-4, 0, -2, 4, 12, 2, 16, 16, 8, 12, 4, 0, 0, 0, 0},      // body
		{-8, 0, -2, -4, 12, 2, 40, 16, 4, 12, 4, 0, 2, 0, -1.5708},  // arms
		{4, 0, -2, 8, 12, 2, 40, 16, 4, 12, 4, 0, 2, 0, -1.5708},
		{-4, 12, -2, 0, 24, 2, 0, 16, 4, 12, 4, 1, 12, 0, 0},     // legs
		{0, 12, -2, 4, 24, 2, 0, 16, 4, 12, 4, -1, 12, 0, 0}
	});

	/** Skeletons: arms hang down and swing as they walk. */
	private static final MobModel SKELETON = new MobModel(new double[][] {
		{-4, -8, -4, 4, 0, 4, 0, 0, 8, 8, 8, 0, 0, 0, 0},
		{-4, 0, -2, 4, 12, 2, 16, 16, 8, 12, 4, 0, 0, 0, 0},
		{-8, 0, -2, -4, 12, 2, 40, 16, 4, 12, 4, -1, 2, 0, 0},
		{4, 0, -2, 8, 12, 2, 40, 16, 4, 12, 4, 1, 2, 0, 0},
		{-4, 12, -2, 0, 24, 2, 0, 16, 4, 12, 4, 1, 12, 0, 0},
		{0, 12, -2, 4, 24, 2, 0, 16, 4, 12, 4, -1, 12, 0, 0}
	});

	private static double[] box(double x0, double y0, double z0, double x1, double y1, double z1,
			double swing, double pivotY, double pivotZ) {
		return new double[] {x0, y0, z0, x1, y1, z1, 0, 0, 1, 1, 1, swing, pivotY, pivotZ, 0};
	}

	/** A guessed shape for any other mob, from its size: an animal on four legs, or an upright mob with two. */
	private static MobModel genericModel(double width, double height) {
		double W = Math.max(2.0, width * 16), H = Math.max(3.0, height * 16);
		java.util.List<double[]> parts = new java.util.ArrayList<>();
		if (H / W > 1.7) { // upright: head, body, arms and legs
			double legH = 0.45 * H, bodyH = 0.35 * H, headH = 0.2 * H;
			double bw = W * 0.8, bd = Math.max(2.0, W * 0.5), hs = Math.min(headH * 1.1, W);
			double top = 24 - H, armW = Math.max(1.5, W * 0.18);
			parts.add(box(-hs / 2, top, -hs / 2, hs / 2, top + headH, hs / 2, 0, 0, 0));
			parts.add(box(-bw / 2, top + headH, -bd / 2, bw / 2, top + headH + bodyH, bd / 2, 0, 0, 0));
			parts.add(box(-bw / 2 - armW, top + headH, -bd / 2, -bw / 2, top + headH + bodyH, bd / 2, -1, top + headH, 0));
			parts.add(box(bw / 2, top + headH, -bd / 2, bw / 2 + armW, top + headH + bodyH, bd / 2, 1, top + headH, 0));
			parts.add(box(-bw / 2, 24 - legH, -bd / 2, 0, 24, bd / 2, 1, 24 - legH, 0));
			parts.add(box(0, 24 - legH, -bd / 2, bw / 2, 24, bd / 2, -1, 24 - legH, 0));
		} else { // an animal on four legs, with a head at the front and a tail
			double legH = 0.4 * H, bodyH = 0.4 * H;
			double bw = W * 0.75, bl = W * 1.6, legW = Math.max(1.5, W * 0.22);
			double bodyTop = 24 - legH - bodyH, bodyBottom = 24 - legH;
			double hs = Math.max(2.0, 0.5 * Math.min(W, H));
			parts.add(box(-bw / 2, bodyTop, -bl / 2, bw / 2, bodyBottom, bl / 2, 0, 0, 0));
			parts.add(box(-hs / 2, 24 - H, -bl / 2 - hs * 0.8, hs / 2, 24 - H + hs, -bl / 2 + hs * 0.2, 0, 0, 0));
			parts.add(box(-W * 0.12, bodyTop, bl / 2, W * 0.12, bodyTop + bodyH * 0.5, bl / 2 + W * 0.7, 0, 0, 0));
			double frontZ = -bl / 2 + legW / 2, backZ = bl / 2 - legW / 2;
			parts.add(box(-bw / 2, bodyBottom, bl / 2 - legW, -bw / 2 + legW, 24, bl / 2, 1, bodyBottom, backZ));
			parts.add(box(bw / 2 - legW, bodyBottom, bl / 2 - legW, bw / 2, 24, bl / 2, -1, bodyBottom, backZ));
			parts.add(box(-bw / 2, bodyBottom, -bl / 2, -bw / 2 + legW, 24, -bl / 2 + legW, -1, bodyBottom, frontZ));
			parts.add(box(bw / 2 - legW, bodyBottom, -bl / 2, bw / 2, 24, -bl / 2 + legW, 1, bodyBottom, frontZ));
		}
		return new MobModel(parts.toArray(new double[0][]));
	}

	private static MobModel modelFor(EntityType<?> type) {
		if (type == EntityType.PIG) return PIG;
		if (type == EntityType.COW) return COW;
		if (type == EntityType.CREEPER) return CREEPER;
		if (type == EntityType.ZOMBIE || type == EntityType.HUSK) return ZOMBIE;
		if (type == EntityType.SKELETON) return SKELETON;
		return null;
	}

	private boolean jWas, kWas;          // J / K were held last tick
	private boolean bWas, vWas;          // B (teleport) / V (dash) were held last tick
	private int actionCooldown;          // ticks before the next dash or teleport
	private static final Identifier HEALTH_ID = Identifier.of("particleform", "pixel_health");
	private int appliedSteps;            // how many blocks the health cut was last set for
	private int healthTick;
	private float healthTaken;           // health your blocks took, given back when you recall them (world side only)
	private int healTick;                // counts how long you have been pulling pixels in
	private static final int HEAL_EVERY = 10;     // ticks between heals while you hold [ (20 ticks = 1 second)
	private static final float HEAL_AMOUNT = 1f;  // health per heal: 1 is half a heart
	private boolean wasGround = true;    // for the ground slam
	private float airMin;                // fastest fall speed since you left the ground
	private double airTop;               // highest point since you left the ground
	/** The slam only happens after a drop this big: just over 3 blocks, where fall damage starts. */
	private static final double SLAM_MIN_DROP = 3.0;

	/** Set while you are a block or a mob: mobs near you give up on you and cannot hurt you. Null otherwise. */
	public static volatile java.util.UUID calmPlayer;
	/** The player who is holding the pixel shield, and which way it faces (read by the damage hook). */
	public static volatile java.util.UUID shieldPlayer;
	public static volatile double shieldFwdX, shieldFwdZ;
	private static boolean calmRegistered;
	private static final Identifier WOOL_TEX = Identifier.of("minecraft", "textures/entity/sheep/sheep_fur.png");

	public ParticleSwarm() {
		instance = this;
		if (!calmRegistered) {
			calmRegistered = true;
			// single player: damage from mobs is ignored while you are a block or a mob
			ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
				java.util.UUID calm = calmPlayer;
				java.util.UUID shield = shieldPlayer;
				// the pixel shield stops projectiles that come from in front of you
				if (shield != null && entity.getUuid().equals(shield) && source.getSource() instanceof ProjectileEntity shot) {
					Vec3d rel = shot.getPos().subtract(entity.getPos());
					if (rel.x * shieldFwdX + rel.z * shieldFwdZ > 0) return false;
				}
				// the nanobot defence blocks mobs and their shots from every side
				java.util.UUID guard = guardPlayer;
				if (guard != null && entity.getUuid().equals(guard) && source.getAttacker() != entity
						&& (source.getAttacker() instanceof MobEntity || source.getSource() instanceof ProjectileEntity)) {
					Entity threat = source.getSource() != null ? source.getSource() : source.getAttacker();
					Vec3d from = threat.getBoundingBox().getCenter();
					// a shot is already on top of you, so look back along its path
					if (threat instanceof ProjectileEntity) from = from.subtract(threat.getVelocity().multiply(3.0));
					if (guardHits.size() < 20) guardHits.add(new double[] {from.x, from.y, from.z, threat.getId()});
					return false;
				}
				return !(calm != null && entity.getUuid().equals(calm) && source.getAttacker() instanceof MobEntity);
			});
			// steal pixels from mobs that die near you
			ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
				java.util.UUID who = stealPlayer;
				if (who == null || !(entity instanceof MobEntity mob)) return;
				if (mob instanceof TameableEntity pet && pet.isTamed()) return;
				PlayerEntity near = mob.getWorld().getPlayerByUuid(who);
				if (near == null || near.squaredDistanceTo(mob) > 18.0 * 18.0) return;
				deaths.add(new double[] {mob.getX(), mob.getY(), mob.getZ(), mob.getWidth(), mob.getHeight(),
					Math.min(0.25, 0.03 + mob.getMaxHealth() * 0.006)});
			});
		}
		// the menu works in every form, so it is checked even when nothing else needs updating
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			tapKey = queuedKey;
			queuedKey = 0;
			boolean down = mc.currentScreen == null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), MENU_KEY);
			if (down && !menuWas && mc.player != null) mc.setScreen(new MenuScreen());
			menuWas = down;
		});
		HudRenderCallback.EVENT.register((context, tickCounter) -> {
			drawBlockBorder(context);
			drawEnergyBar(context);
		});
	}

	/** True while particles (or a disguise) are showing, so the normal player model should be hidden. */
	public boolean hasForm() {
		// near the end of the change back, your body appears while the last pixels fly off it
		return haveForm && !(form == Form.HUMAN && returning <= REVEAL_TICKS);
	}

	/** True when anything needs updating each tick. */
	public boolean busy() {
		return form != Form.HUMAN || haveForm || !anchorPositions.isEmpty() || !copies.isEmpty() || !trail.isEmpty()
			|| flightLoss > 0f || !flightTrail.isEmpty()
			|| !mines.isEmpty() || !debris.isEmpty() || !suck.isEmpty()
			|| spentBody > 0f || spentFeet > 0f || spentArms > 0f || pendingReturn > 0f
			|| appliedSteps != 0; // keep going until your health has been put back
	}

	public void reset() {
		form = Form.HUMAN;
		eff = Form.HUMAN;
		grantedFlight = false;
		flightLoss = 0f;
		flightExhausted = false;
		lossStamp = -1;
		flightTrail.clear();
		anchorStates.clear();
		anchorPositions.clear();
		anchorSolid.clear();
		healthTaken = 0f;
		copies.clear();
		trail.clear();
		mines.clear();
		debris.clear();
		suck.clear();
		spentBody = spentFeet = spentArms = pendingReturn = 0f;
		stealPlayer = null;
		stopMoves();
		MinecraftClient mc = MinecraftClient.getInstance();
		if (blockHitbox && mc.player != null) updateHitbox(mc, mc.player, false);
		else blockHitbox = false;
		releasePossession();
		calmPlayer = null;
		if (sizeStage != 0 && mc.player != null) setSize(mc, mc.player, 0);
		bridgeY = Double.NaN;
		flyers.clear();
		java.util.Arrays.fill(borrowed, 0);
		clear();
	}

	private void clear() {
		active = 0;
		haveForm = false;
		hasLast = false;
		disguise = null;
		cell = null;
		settle = 0;
		returning = 0;
		appearing = 0;
		melt = 0f;
		boatTicks = 0;
		crouchTicks = 0;
		fallStretch = 0f;
		slamTimer = 0;
		// armour textures are read again next time, so a new resource pack is picked up
		for (java.util.Optional<NativeImage> img : armorImages.values()) img.ifPresent(NativeImage::close);
		armorImages.clear();
	}

	public void nextForm(ClientPlayerEntity p) {
		setForm(p, form.next());
	}

	public void setForm(ClientPlayerEntity p, Form next) {
		if (next == form) return;
		appearing = form == Form.HUMAN ? APPEAR_TICKS : 0;
		form = next;
		disguise = null;
		cell = null;
		settle = 0;
		melt = 0f;
		boatTicks = 0;
		crouchTicks = 0;
		if (next != Form.CUBE) releasePossession();
		returning = next == Form.HUMAN && haveForm ? RETURN_TICKS : 0;
		// the disguise message is sent once the block is known
		if (next != Form.DISGUISE) p.sendMessage(Text.literal(next.label), true);
	}

	// --------------------------------------------------------------- hitbox

	/** Makes your hitbox one block (1x1x1) while you are a block. The PlayerDimensionsMixin reads blockHitbox. */
	private void updateHitbox(MinecraftClient mc, ClientPlayerEntity p, boolean on) {
		// as a mob you get that mob's size, as a block you get 1 x 1 x 1
		// squeezing makes you small enough for a one-block gap
		boolean squeeze = squeezeOn && !on;
		float w = on && mimicActive ? Math.max(0.3f, mimicW) : squeeze ? 0.6f : 1f;
		float h = on && mimicActive ? Math.max(0.3f, mimicH) : squeeze ? 0.6f : 1f;
		boolean want = on || squeeze;
		if (blockHitbox == want && hitboxWidth == w && hitboxHeight == h) return;
		blockHitbox = want;
		hitboxWidth = w;
		hitboxHeight = h;
		hitboxPlayer = p.getUuid();
		p.calculateDimensions();
		MinecraftServer server = mc.getServer();
		if (server != null) {
			java.util.UUID id = p.getUuid();
			server.execute(() -> {
				ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
				if (sp != null) sp.calculateDimensions();
			});
		}
	}

	// ---------------------------------------------------------------- flight

	/**
	 * Single player only: Swarm form lets you fly like in Creative (double-tap jump).
	 * Leaving Swarm form removes flight straight away; the fall that follows does no damage.
	 */
	public void updateFlight(MinecraftClient mc, ClientPlayerEntity p) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		boolean want = (form == Form.SWARM && !flightExhausted) || mobFlies();
		if (!want && !grantedFlight) return;
		java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			if (sp.isCreative() || sp.isSpectator()) {
				grantedFlight = false;
			} else if (want) {
				if (!sp.getAbilities().allowFlying) {
					sp.getAbilities().allowFlying = true;
					sp.sendAbilitiesUpdate();
				}
				grantedFlight = true;
			} else if (grantedFlight) {
				if (sp.getAbilities().allowFlying) {
					sp.getAbilities().allowFlying = false;
					sp.getAbilities().flying = false;
					sp.sendAbilitiesUpdate();
				}
				sp.fallDistance = 0f;
				if (sp.isOnGround() || sp.isTouchingWater()) grantedFlight = false;
			}
		});
	}

	/** Flying shape: a spiralling comet when moving, a slow whirlwind when hovering. */
	private void flightTargets(ClientPlayerEntity p, int n, double mx, double my, double mz) {
		double speed = Math.sqrt(mx * mx + my * my + mz * mz);
		boolean moving = speed > 0.08;
		Vec3d dir = moving ? new Vec3d(mx / speed, my / speed, mz / speed) : new Vec3d(0, 1, 0);
		Vec3d side = Math.abs(dir.y) > 0.95 ? new Vec3d(1, 0, 0) : dir.crossProduct(new Vec3d(0, 1, 0)).normalize();
		Vec3d up = side.crossProduct(dir);
		double length = Math.min(4.0, 1.0 + speed * 4.0);
		double cx = p.getX(), cy = p.getY() + 0.9, cz = p.getZ();

		for (int i = 0; i < n; i++) {
			double t = 1.0 - (double) i / n;          // 0 = front (your head), 1 = tail (your feet)
			double spread = ((i * 0.618034) % 1.0);   // fixed random-looking value per particle
			double angle, radius, along;
			if (moving) {
				angle = i * 2.399963 + age * 0.35 - t * 6.0;
				radius = (0.15 + 0.4 * Math.sin(Math.PI * Math.min(1.0, t * 1.4 + 0.15))) * Math.sqrt(spread);
				along = 0.4 - t * length;
				tsz[i] = (float) (1.15 - 0.75 * t);
			} else {
				angle = i * 2.399963 + age * 0.22;
				radius = 0.2 + 0.45 * (1.0 - t) + 0.2 * spread;
				along = 0.9 - t * 1.8;
				tsz[i] = 0.85f;
			}
			double c = Math.cos(angle) * radius, s = Math.sin(angle) * radius;
			tx[i] = cx + dir.x * along + side.x * c + up.x * s;
			ty[i] = cy + dir.y * along + side.y * c + up.y * s;
			tz[i] = cz + dir.z * along + side.z * c + up.z * s;
		}
	}

	/** Slumps the cube or disguise into a round puddle of pixels, top first. */
	private void meltTargets(ClientPlayerEntity p, int n, boolean disguised) {
		double px = p.getX(), py = p.getY(), pz = p.getZ();
		double bx = disguised ? cell.getX() + 0.5 : px;
		double by = disguised ? cell.getY() : py;
		double bz = disguised ? cell.getZ() + 0.5 : pz;
		double cx = MathHelper.lerp((double) melt, bx, px);
		double cz = MathHelper.lerp((double) melt, bz, pz);

		for (int i = 0; i < n; i++) {
			double height = MathHelper.clamp(ty[i] - by, 0.0, 1.0);
			double m = MathHelper.clamp(melt * 1.8 - (1.0 - height) * 0.8, 0.0, 1.0);
			m = m * m * (3.0 - 2.0 * m);

			double angle = i * 2.399963;
			double radius = Math.sqrt((i * 0.754877) % 1.0) * 1.25;
			// uneven, slowly oozing edge
			radius *= 1.0 + 0.18 * Math.sin(angle * 3.0) * Math.sin(angle * 5.0 + p.age * 0.05);
			double thickness = 0.04 + 0.14 * Math.max(0.0, 1.0 - radius / 1.25) * ((i * 0.618034) % 1.0);

			tx[i] = cx + MathHelper.lerp(m, tx[i] - bx, Math.cos(angle) * radius);
			ty[i] = MathHelper.lerp(m, ty[i], py + thickness);
			tz[i] = cz + MathHelper.lerp(m, tz[i] - bz, Math.sin(angle) * radius);
			tsz[i] = (float) MathHelper.lerp(m, (double) tsz[i], 1.4);
		}
	}

	// ---------------------------------------------------------------- boat

	/** Swarm form turns into a boat on water. A short delay stops it flickering while bobbing. */
	private void updateBoat(MinecraftClient mc, ClientPlayerEntity p) {
		boolean onWater = p.isTouchingWater()
			|| isWater(mc, BlockPos.ofFloored(p.getX(), p.getY() - 0.4, p.getZ()));
		if (form != Form.SWARM || p.getAbilities().flying) {
			boatTicks = 0;
		} else if (onWater) {
			if (boatTicks == 0) p.sendMessage(Text.literal("Boat form"), true);
			boatTicks = 10;
		} else if (boatTicks > 0 && --boatTicks == 0) {
			p.sendMessage(Text.literal(Form.SWARM.label), true);
		}
		waterY = findSurface(mc, p);
		// floating and rowing change how you move, so they are single player only
		if (boatTicks > 0 && mc.getServer() != null && p.isTouchingWater()) sail(mc, p);
	}

	/** Floats you at the surface and speeds you up when holding forward. Sneak dives, jump works as usual. */
	private void sail(MinecraftClient mc, ClientPlayerEntity p) {
		if (p.isSneaking()) return;
		BlockPos pos = BlockPos.ofFloored(p.getX(), p.getY(), p.getZ());
		for (int k = 0; k < 4 && isWater(mc, pos.up()); k++) pos = pos.up();
		double floatY = pos.getY() + 0.7;

		Vec3d v = p.getVelocity();
		double vx = v.x, vy = v.y, vz = v.z;
		if (!p.input.jumping) vy = MathHelper.clamp((floatY - p.getY()) * 0.2, -0.1, 0.18);
		if (p.horizontalCollision) vy = 0.3; // hop up onto the shore
		if (p.input.movementForward > 0) {
			double yaw = Math.toRadians(p.getYaw());
			vx += (-Math.sin(yaw) * 0.35 - vx) * 0.25;
			vz += (Math.cos(yaw) * 0.35 - vz) * 0.25;
		}
		p.setVelocity(vx, vy, vz);
	}

	/** Looks for the top of the water just below or above your feet. NaN if there is none close by. */
	private static double findSurface(MinecraftClient mc, ClientPlayerEntity p) {
		BlockPos pos = BlockPos.ofFloored(p.getX(), p.getY(), p.getZ());
		if (!isWater(mc, pos)) pos = pos.down();
		if (!isWater(mc, pos)) return Double.NaN;
		for (int k = 0; k < 3 && isWater(mc, pos.up()); k++) pos = pos.up();
		if (isWater(mc, pos.up())) return Double.NaN;
		return pos.getY() + mc.world.getFluidState(pos).getHeight(mc.world, pos);
	}

	private static boolean isWater(MinecraftClient mc, BlockPos pos) {
		return mc.world.getFluidState(pos).isIn(FluidTags.WATER);
	}

	private void boatTargets(ClientPlayerEntity p, int n, double speed) {
		double yaw = Math.toRadians(p.getYaw());
		double fx = -Math.sin(yaw), fz = Math.cos(yaw);
		double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
		double bob = Math.sin(p.age * 0.15) * 0.015;
		// keep the floor of the boat just above the water, unless you are diving
		double base = p.getY() + 0.25;
		if (!p.isSneaking() && !Double.isNaN(waterY) && Math.abs(waterY - p.getY()) < 1.2) base = waterY + 0.07;
		double stroke = Math.sin(p.age * 0.5) * Math.min(1.0, speed * 6.0); // paddles move when you do

		for (int i = 0; i < n; i++) {
			float[] q = boatPoints[(int) ((long) i * boatPoints.length / n)];
			double side = q[0] / 16.0, high = q[1] / 16.0, ahead = q[2] / 16.0;
			if (Math.abs(q[0]) > 9.5f) { // paddles swing
				double out = (Math.abs(q[0]) - 9.5f) / 16.0;
				ahead += stroke * out * 0.9;
				high += Math.cos(p.age * 0.5) * Math.min(1.0, speed * 6.0) * out * 0.35;
			}
			tx[i] = p.getX() + rx * side + fx * ahead;
			ty[i] = base + bob + high;
			tz[i] = p.getZ() + rz * side + fz * ahead;
			tsz[i] = 1.15f;
		}
	}

	private float[][] makeBoatPoints() {
		java.util.List<float[]> list = new java.util.ArrayList<>();
		// floor
		for (int x = -8; x <= 8; x++) {
			for (int z = -12; z <= 12; z++) wood(list, x, 0, z, x % 4 == 0 ? 0.7f : 0.9f);
		}
		// walls, with a darker rim along the top
		for (int y = 1; y <= 8; y++) {
			float shade = y == 8 ? 0.65f : y % 4 == 0 ? 0.75f : 1f;
			for (int z = -13; z <= 13; z++) {
				wood(list, -9, y, z, shade);
				wood(list, 9, y, z, shade);
			}
			for (int x = -8; x <= 8; x++) {
				wood(list, x, y, -13, shade);
				wood(list, x, y, y > 4 ? 15 : 14, shade); // slightly raised front
			}
		}
		// paddles: a shaft sloping down to a flat blade on each side
		for (int s = -1; s <= 1; s += 2) {
			for (int k = 0; k <= 12; k++) wood(list, s * (10 + k), 9 - k * 0.6f, 0, 0.55f);
			for (int k = 0; k < 4; k++) {
				for (int z = -2; z <= 2; z++) wood(list, s * (22 + k), 2 - k * 0.6f, z, 0.6f);
			}
		}
		java.util.Collections.shuffle(list, rng);
		list.sort((a, c) -> Float.compare(a[1], c[1]));
		return list.toArray(new float[0][]);
	}

	private void wood(java.util.List<float[]> list, float x, float y, float z, float shade) {
		float k = shade * (0.9f + rng.nextFloat() * 0.18f);
		list.add(new float[] {x, y, z, 0.66f * k, 0.52f * k, 0.31f * k});
	}

	// ------------------------------------------------------- block left behind

	/** Which fifth of your pixels a particle belongs to: 0 to 4. Spread evenly over your whole body. */
	private static int group(int i) {
		return ((i * 37) % 100) * BLOCK_STEPS / 100;
	}

	/** True while this particle is away inside one of the blocks left behind. */
	private boolean isAway(int i) {
		return group(i) < anchorPositions.size();
	}

	private void recallAll(ClientPlayerEntity p, String message) {
		// the pixels reappear inside their block and fly back to you
		if (haveForm) {
			for (int i = 0; i < active; i++) {
				int gi = group(i);
				if (gi >= anchorPositions.size()) continue;
				BlockPos at = anchorPositions.get(gi);
				x[i] = ox[i] = at.getX() + 0.5 + (rng.nextDouble() - .5);
				y[i] = oy[i] = at.getY() + 0.5 + (rng.nextDouble() - .5);
				z[i] = oz[i] = at.getZ() + 0.5 + (rng.nextDouble() - .5);
			}
		}
		removeSolidBlocks();
		anchorStates.clear();
		anchorPositions.clear();
		anchorSolid.clear();
		p.sendMessage(Text.literal(message), true);
	}

	/** J: leave another block (20% of your pixels) here. K: recall every block. Hitting 0% recalls everything. */
	private void anchorKey(MinecraftClient mc, ClientPlayerEntity p) {
		long window = mc.getWindow().getHandle();
		boolean jDown = mc.currentScreen == null && InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_J);
		boolean kDown = keyDown(mc, GLFW.GLFW_KEY_K);
		boolean jPressed = jDown && !jWas;
		boolean kPressed = kDown && !kWas;
		jWas = jDown;
		kWas = kDown;
		if (actionCooldown > 0) actionCooldown--;
		updateHealth(mc);
		updateSolid(mc, p);

		boolean bDown = keyDown(mc, GLFW.GLFW_KEY_B);
		boolean bPressed = bDown && !bWas;
		bWas = bDown;
		if (bPressed) {
			teleport(mc, p);
			return;
		}

		if (kPressed) {
			boolean hadCopies = !copies.isEmpty();
			absorbAll(p);
			copies.clear();
			releasePossession();
			if (anchorPositions.isEmpty()) {
				p.sendMessage(Text.literal(hadCopies || !suck.isEmpty() ? "Pixels flowing back to you" : "Nothing to recall"), true);
			} else {
				recallAll(p, hadCopies ? "All blocks and copies flowing back to you" : "All blocks recalled");
			}
			return;
		}
		if (!jPressed) return;

		if (eff != Form.DISGUISE || disguise == null) {
			p.sendMessage(Text.literal("Crouch (Shift) in Swarm form to become a block, then press J"), true);
			return;
		}
		BlockPos here = cell != null ? cell : BlockPos.ofFloored(p.getX(), p.getY() + 0.5, p.getZ());
		if (anchorPositions.contains(here)) {
			p.sendMessage(Text.literal("There is already a block here - move first"), true);
			return;
		}
		int maxBlocks = Math.max(1, Math.round((BLOCK_STEPS - 1) * (1f - heartLoss)));
		if (!freeEnergy(p) && anchorPositions.size() >= maxBlocks) {
			p.sendMessage(Text.literal("Too few hearts for another block (you can have " + maxBlocks + ")"), true);
			return;
		}
		if (anchorPositions.size() + 1 >= BLOCK_STEPS) {
			// that would leave you with 0% pixels
			recallAll(p, "0% pixels left - all blocks recalled");
			return;
		}
		anchorStates.add(disguise);
		anchorPositions.add(here);
		anchorSolid.add(new int[] {0});
		int left = 100 - anchorPositions.size() * 100 / BLOCK_STEPS;
		p.sendMessage(Text.literal("Block left behind - " + left + "% pixels and health left (K recalls all)"), true);
	}

	/** Fewer pixels, less health: each block you leave behind takes 20% of your maximum health. Single player only. */
	private void updateHealth(MinecraftClient mc) {
		final int steps = anchorPositions.size();
		boolean refresh = ++healthTick % 40 == 0; // also fixes it after dying
		if (steps == appliedSteps && !refresh) return;
		appliedSteps = steps;
		MinecraftServer server = mc.getServer();
		if (server == null || mc.player == null) return;
		java.util.UUID id = mc.player.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			EntityAttributeInstance inst = sp.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH);
			if (inst == null) return;
			float before = sp.getHealth();
			inst.removeModifier(HEALTH_ID);
			if (steps > 0) {
				inst.addTemporaryModifier(new EntityAttributeModifier(HEALTH_ID, -0.2 * steps,
					EntityAttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
			}
			if (!sp.isAlive()) {
				healthTaken = 0f;
				return;
			}
			if (before > sp.getMaxHealth()) {
				healthTaken += before - sp.getMaxHealth(); // remember what the block took
				sp.setHealth(sp.getMaxHealth());
			}
			if (steps == 0 && healthTaken > 0f) {
				sp.heal(healthTaken); // all blocks are back, so their health is too
				healthTaken = 0f;
			}
		});
	}

	/** Once you step out of a block you left behind, a real solid block is placed there. Single player only. */
	private void updateSolid(MinecraftClient mc, ClientPlayerEntity p) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		java.util.UUID id = p.getUuid();
		for (int k = 0; k < anchorPositions.size(); k++) {
			int[] st = anchorSolid.get(k);
			if (st[0] != 0) continue;
			BlockPos pos = anchorPositions.get(k);
			if (p.getBoundingBox().intersects(new Box(pos))) continue; // never trap you inside it
			st[0] = 1;
			BlockState state = anchorStates.get(k);
			server.execute(() -> {
				ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
				if (sp == null) {
					st[0] = 0;
					return;
				}
				var world = sp.getServerWorld();
				if (world.getBlockState(pos).isAir()) {
					BlockState place = state.getBlock() instanceof LeavesBlock ? state.with(LeavesBlock.PERSISTENT, true) : state;
					world.setBlockState(pos, place);
					st[0] = 2;
				} else {
					st[0] = 3; // something is already there, so this one stays visual
				}
			});
		}
	}

	/** Takes the real blocks back out of the world when you recall them. */
	private void removeSolidBlocks() {
		MinecraftClient mc = MinecraftClient.getInstance();
		MinecraftServer server = mc.getServer();
		if (server == null || mc.player == null) return;
		java.util.List<BlockPos> ps = new java.util.ArrayList<>();
		java.util.List<BlockState> sts = new java.util.ArrayList<>();
		for (int k = 0; k < anchorPositions.size(); k++) {
			if (anchorSolid.get(k)[0] == 2) {
				ps.add(anchorPositions.get(k));
				sts.add(anchorStates.get(k));
			}
		}
		if (ps.isEmpty()) return;
		java.util.UUID id = mc.player.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			var world = sp.getServerWorld();
			for (int k = 0; k < ps.size(); k++) {
				if (world.getBlockState(ps.get(k)).getBlock() == sts.get(k).getBlock()) {
					world.setBlockState(ps.get(k), Blocks.AIR.getDefaultState());
				}
			}
		});
	}

	/** B: look towards one of your blocks and press B to turn to pixels and reappear there. Single player only. */
	private void teleport(MinecraftClient mc, ClientPlayerEntity p) {
		if (anchorPositions.isEmpty()) {
			p.sendMessage(Text.literal("No blocks to teleport to (J leaves one)"), true);
			return;
		}
		MinecraftServer server = mc.getServer();
		if (server == null) {
			p.sendMessage(Text.literal("Teleport works in single player only"), true);
			return;
		}
		if (actionCooldown > 0) return;
		Vec3d look = p.getRotationVec(1f);
		Vec3d eye = p.getEyePos();
		int best = -1;
		double bestDot = 0.3;
		for (int k = 0; k < anchorPositions.size(); k++) {
			BlockPos c = anchorPositions.get(k);
			Vec3d d = new Vec3d(c.getX() + 0.5 - eye.x, c.getY() + 0.5 - eye.y, c.getZ() + 0.5 - eye.z);
			double len = d.length();
			if (len < 1.0) continue;
			double dot = d.dotProduct(look) / len;
			if (dot > bestDot) {
				bestDot = dot;
				best = k;
			}
		}
		if (best < 0) {
			p.sendMessage(Text.literal("Look towards one of your blocks, then press B"), true);
			return;
		}
		BlockPos target = anchorPositions.get(best);
		final double tx2 = target.getX() + 0.5, ty2 = target.getY() + (anchorSolid.get(best)[0] == 2 ? 1.0 : 0.0), tz2 = target.getZ() + 0.5;
		java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			sp.requestTeleport(tx2, ty2, tz2);
			sp.fallDistance = 0f;
		});
		scatter(0.7f);
		actionCooldown = 20;
		p.sendMessage(Text.literal("Teleported"), true);
	}

	/** N: leave a still copy of your pixels, exactly as they look right now. The oldest goes after 5. */
	private void copyKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = keyDown(mc, GLFW.GLFW_KEY_N);
		boolean pressed = down && !nWas;
		nWas = down;
		if (!pressed) return;
		if (!haveForm || active == 0) {
			p.sendMessage(Text.literal("Turn into pixels first (G), then press N"), true);
			return;
		}
		if (!freeEnergy(p) && have() < COPY_PIXELS) {
			p.sendMessage(Text.literal("Not enough pixels for a copy (needs " + (int) (COPY_PIXELS * 100) + "%)"), true);
			return;
		}
		int count = 0;
		for (int i = 0; i < active; i++) if (!isAway(i) && !isLost(i) && sz[i] >= 0.02f) count++;
		Copy c = new Copy();
		c.n = count;
		c.x = new double[count]; c.y = new double[count]; c.z = new double[count];
		c.r = new float[count]; c.g = new float[count]; c.b = new float[count]; c.size = new float[count];
		int j = 0;
		for (int i = 0; i < active; i++) {
			if (isAway(i) || isLost(i) || sz[i] < 0.02f) continue;
			c.x[j] = x[i]; c.y[j] = y[i]; c.z[j] = z[i];
			c.r[j] = r[i]; c.g[j] = g[i]; c.b[j] = b[i];
			c.size[j] = sz[i];
			j++;
		}
		copies.add(c);
		int maxCopies = Math.max(1, Math.round(MAX_COPIES * (1f - heartLoss)));
		while (copies.size() > maxCopies) copies.remove(0);
		p.sendMessage(Text.literal("Pixel copy made (" + copies.size() + "/" + maxCopies + ") - K takes the pixels back"), true);
	}

	/** M: while melted into a puddle (Block form, hold Shift), wrap the nearest mob and become a pixelated copy of it. M again turns you back. */
	private void possessKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = mc.currentScreen == null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), GLFW.GLFW_KEY_M);
		boolean pressed = down && !mWas;
		mWas = down;
		if (!pressed) return;

		if (mimicActive) {
			releasePossession();
			p.sendMessage(Text.literal("Back to a block"), true);
			return;
		}
		if (eff != Form.CUBE || melt < 0.5f) {
			p.sendMessage(Text.literal("Melt into a puddle first (G to Block form, hold Shift), then press M near a mob"), true);
			return;
		}
		Entity best = null;
		double bestDist = 36.0;
		for (Entity ent : mc.world.getOtherEntities(p, p.getBoundingBox().expand(6.0), ent -> ent instanceof MobEntity)) {
			double d = ent.squaredDistanceTo(p);
			if (d < bestDist) {
				bestDist = d;
				best = ent;
			}
		}
		if (best == null) {
			p.sendMessage(Text.literal("No mob close enough"), true);
			return;
		}
		startMimic(mc, best);
		String babyNote = mimicBaby ? " (baby)" : wantBaby ? " (no baby form, so a grown-up)" : "";
		p.sendMessage(Text.literal("Turning into: ").append(best.getName()).append(Text.literal(babyNote + powerHint(best.getType()) + " (M turns back)")), true);
	}

	/** Reads the mob's own texture so your pixels get its colours, and remembers its size. */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private void startMimic(MinecraftClient mc, Entity e) {
		Identifier tex = null;
		try {
			var renderer = mc.getEntityRenderDispatcher().getRenderer(e);
			tex = ((net.minecraft.client.render.entity.EntityRenderer) renderer).getTexture(e);
		} catch (Exception ex) {
			ParticleFormClient.LOGGER.warn("Could not find the texture of {}", e.getType(), ex);
		}
		NativeImage img = tex == null ? null : armorImage(mc, tex);
		mimicTex = tex;
		mimicType = e.getType();
		mimicSwing = 0;
		mimicSoundTimer = 100;
		mimicEntity = null;
		try {
			mimicEntity = e.getType().create(mc.world);
		} catch (Exception ex) {
			ParticleFormClient.LOGGER.warn("Could not make a copy of {}", e.getType(), ex);
		}
		// baby form: when U is on, or when the mob you copy is a baby itself
		mimicBaby = false;
		if ((wantBaby || (e instanceof MobEntity real && real.isBaby())) && mimicEntity instanceof MobEntity spare) {
			spare.setBaby(true);
			spare.calculateDimensions();
			mimicBaby = spare.isBaby();
		}
		final Entity dimSrc = mimicEntity != null ? mimicEntity : e;
		int total = 0;
		float[] pr = new float[0], pg = new float[0], pb = new float[0];
		if (img != null) {
			int w = img.getWidth(), h = img.getHeight();
			pr = new float[w * h]; pg = new float[w * h]; pb = new float[w * h];
			for (int j = 0; j < h; j++) {
				for (int i = 0; i < w; i++) {
					int c = img.getColor(i, j); // ABGR
					if ((c >>> 24) < 128) continue;
					pr[total] = (c & 255) / 255f;
					pg[total] = ((c >> 8) & 255) / 255f;
					pb[total] = ((c >> 16) & 255) / 255f;
					total++;
				}
			}
		}
		mimicModel = modelFor(e.getType());
		mimicGeneric = mimicModel == null;
		if (mimicGeneric) mimicModel = genericModel(dimSrc.getWidth(), dimSrc.getHeight());
		for (int i = 0; i < MAX; i++) {
			if (!mimicGeneric && img != null) {
				// each part of the mob takes colours from its own area of the texture
				double[] q = mimicModel.parts[mimicModel.part(i)];
				int u0 = (int) q[6], v0 = (int) q[7];
				int rw = (int) (2 * (q[8] + q[10])), rh = (int) (q[10] + q[9]);
				float cr = 0.93f, cg = 0.6f, cb = 0.6f;
				for (int tries = 0; tries < 8; tries++) {
					int tu = Math.min(img.getWidth() - 1, u0 + rng.nextInt(Math.max(1, rw)));
					int tv = Math.min(img.getHeight() - 1, v0 + rng.nextInt(Math.max(1, rh)));
					int c = img.getColor(tu, tv); // ABGR
					if ((c >>> 24) < 128) continue;
					cr = (c & 255) / 255f; cg = ((c >> 8) & 255) / 255f; cb = ((c >> 16) & 255) / 255f;
					break;
				}
				mimicR[i] = cr; mimicG[i] = cg; mimicB[i] = cb;
			} else if (total > 0) {
				int k = rng.nextInt(total);
				mimicR[i] = pr[k]; mimicG[i] = pg[k]; mimicB[i] = pb[k];
			} else {
				mimicR[i] = mimicG[i] = mimicB[i] = 0.6f;
			}
		}
		mimicW = dimSrc.getWidth();
		mimicH = dimSrc.getHeight();
		mimicId = e.getId();
		mimicTicks = 24;
		mimicActive = true;
	}

	/** Goes back to being a plain block. */
	private void releasePossession() {
		mimicEntity = null;
		mimicType = null;
		mimicActive = false;
		mimicBaby = false;
		mimicId = -1;
		mimicTicks = 0;
	}

	/** First your pixels wrap around the mob, then they gather into its shape where you stand. */
	private void mimicTargets(MinecraftClient mc, ClientPlayerEntity p, int n) {
		Entity e = mimicTicks > 0 ? mc.world.getEntityById(mimicId) : null;
		if (mimicTicks > 0) mimicTicks--;
		if (e == null && captureTargets(mc, p, n)) return;
		if (e == null && mimicModel != null) {
			modelTargets(p, n);
			return;
		}
		Box b;
		if (e != null) {
			b = e.getBoundingBox();
		} else {
			double hw = mimicW / 2.0;
			b = new Box(p.getX() - hw, p.getY(), p.getZ() - hw, p.getX() + hw, p.getY() + mimicH, p.getZ() + hw);
		}
		shellTargets(b.expand(0.03), n);
	}

	/** Left click as a mob: it attacks in its own way. Every few seconds it also makes its own noise. */
	private void mobActionKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = mc.currentScreen == null && mc.options.attackKey.isPressed();
		boolean pressed = down && !atkWas;
		atkWas = down;
		if (!mimicActive || mimicTicks > 0) return;

		if (--mimicSoundTimer <= 0) {
			playMobSound(mc, p);
			mimicSoundTimer = 100 + rng.nextInt(180);
		}
		if (!pressed || actionCooldown > 0) return;
		mimicSwing = 10;
		actionCooldown = 15;
		if (mimicType == EntityType.CREEPER) {
			// a creeper fizzes and bursts into pixels, with no real explosion
			scatter(2.2f);
			mc.world.playSound(p, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_CREEPER_PRIMED, SoundCategory.HOSTILE, 1f, 1f);
		} else if (mimicType == EntityType.ENDERMAN) {
			enderTeleport(mc, p);
		} else {
			double yaw = Math.toRadians(p.getYaw());
			Vec3d v = p.getVelocity();
			p.setVelocity(v.x - Math.sin(yaw) * 0.5, Math.max(v.y, 0.1), v.z + Math.cos(yaw) * 0.5);
			playMobSound(mc, p);
			meleeStrike(mc, p);
		}
	}

	/** Makes the mob's own noise. A spare mob on the world's side makes the sound, so this works in single player only. */
	private void playMobSound(MinecraftClient mc, ClientPlayerEntity p) {
		MinecraftServer server = mc.getServer();
		if (server == null || mimicType == null) return;
		final java.util.UUID id = p.getUuid();
		final EntityType<?> type = mimicType;
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			Entity ent = type.create(sp.getServerWorld());
			if (ent instanceof MobEntity mob) {
				mob.setPosition(sp.getX(), sp.getY(), sp.getZ());
				mob.playAmbientSound();
			}
		});
	}

	// ------------------------------------------------------------ mob powers

	private static boolean isFlyer(EntityType<?> t) {
		return t == EntityType.BAT || t == EntityType.PHANTOM || t == EntityType.ALLAY || t == EntityType.VEX
			|| t == EntityType.PARROT || t == EntityType.BEE || t == EntityType.BLAZE || t == EntityType.GHAST;
	}

	private static boolean isJumper(EntityType<?> t) {
		return t == EntityType.RABBIT || t == EntityType.FROG || t == EntityType.GOAT || t == EntityType.SLIME
			|| t == EntityType.MAGMA_CUBE;
	}

	private static boolean isSwimmer(EntityType<?> t) {
		return t == EntityType.DOLPHIN || t == EntityType.COD || t == EntityType.SALMON || t == EntityType.TROPICAL_FISH
			|| t == EntityType.PUFFERFISH || t == EntityType.SQUID || t == EntityType.GLOW_SQUID || t == EntityType.GUARDIAN
			|| t == EntityType.ELDER_GUARDIAN || t == EntityType.AXOLOTL || t == EntityType.TURTLE || t == EntityType.DROWNED;
	}

	/** True while you are a mob that flies. */
	private boolean mobFlies() {
		return mimicActive && mimicTicks <= 0 && mimicType != null && isFlyer(mimicType);
	}

	/** What you can do as this mob, shown when you turn into it. */
	private static String powerHint(EntityType<?> t) {
		if (t == EntityType.SPIDER || t == EntityType.CAVE_SPIDER) return ". Power: push into a wall to climb it";
		if (t == EntityType.CHICKEN) return ". Power: hold jump in the air to glide";
		if (t == EntityType.ENDERMAN) return ". Power: left click to teleport";
		if (isFlyer(t)) return ". Power: double-tap jump to fly";
		if (isJumper(t)) return ". Power: a big jump";
		if (isSwimmer(t)) return ". Power: fast swimming";
		if (t == EntityType.IRON_GOLEM) return ". Power: left click for a heavy smash";
		return "";
	}

	/** Powers that work all the time while you are a mob. */
	private void mobPower(MinecraftClient mc, ClientPlayerEntity p) {
		if (!mimicActive || mimicTicks > 0 || mimicType == null) return;
		EntityType<?> t = mimicType;
		Vec3d v = p.getVelocity();
		if (p.isOnGround()) powerJumped = false;

		if (t == EntityType.SPIDER || t == EntityType.CAVE_SPIDER) {
			// climb: push into a wall to go up, crouch to hold on
			if (p.horizontalCollision && (p.input.movementForward != 0 || p.input.movementSideways != 0)) {
				p.setVelocity(v.x, p.isSneaking() ? 0.0 : 0.2, v.z);
				p.fallDistance = 0f;
				noFall(mc, p);
			}
		} else if (t == EntityType.CHICKEN) {
			// glide: hold jump while falling
			if (!p.isOnGround() && v.y < -0.1 && p.input.jumping && !p.getAbilities().flying) {
				p.setVelocity(v.x * 1.03, -0.08, v.z * 1.03);
				p.fallDistance = 0f;
				noFall(mc, p);
			}
		} else if (isJumper(t)) {
			// a big jump, once per jump
			if (!powerJumped && !p.isOnGround() && p.input.jumping && v.y > 0.30 && v.y < 0.345) {
				p.setVelocity(v.x, 0.75, v.z);
				powerJumped = true;
			}
		} else if (isSwimmer(t) && p.isTouchingWater() && p.input.movementForward > 0) {
			Vec3d look = p.getRotationVec(1f);
			if (v.length() < 0.8) p.setVelocity(v.add(look.multiply(0.05)));
		}
	}

	/** Stops fall damage on the world's side for a moment (single player). */
	private void noFall(MinecraftClient mc, ClientPlayerEntity p) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		final java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp != null) sp.fallDistance = 0f;
		});
	}

	/** Enderman: left click teleports you up to 12 blocks where you look, stopping before a wall. */
	private void enderTeleport(MinecraftClient mc, ClientPlayerEntity p) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		Vec3d look = p.getRotationVec(1f).normalize();
		double bx = p.getX(), by = p.getY(), bz = p.getZ();
		double ux = bx, uy = by, uz = bz;
		for (int k = 1; k <= 24; k++) {
			double d = k * 0.5;
			double nx = bx + look.x * d, ny = by + look.y * d, nz = bz + look.z * d;
			if (!p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(nx - bx, ny - by, nz - bz))) break;
			ux = nx; uy = ny; uz = nz;
		}
		if (ux == bx && uy == by && uz == bz) return;
		final double fx = ux, fy = uy, fz = uz;
		final java.util.UUID id = p.getUuid();
		scatter(1.4f);
		mc.world.playSound(p, bx, by, bz, SoundEvents.ENTITY_ENDERMAN_TELEPORT, SoundCategory.HOSTILE, 1f, 1f);
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			sp.requestTeleport(fx, fy, fz);
			sp.fallDistance = 0f;
		});
	}

	/** Left click as a fighting mob (a monster or an iron golem) hurts whatever is right in front of you. */
	private void meleeStrike(MinecraftClient mc, ClientPlayerEntity p) {
		boolean fighter = mimicEntity instanceof net.minecraft.entity.mob.Monster || mimicType == EntityType.IRON_GOLEM;
		if (!fighter) return;
		double damage = 3.0;
		if (mimicEntity instanceof LivingEntity le) {
			try {
				damage = le.getAttributeValue(EntityAttributes.GENERIC_ATTACK_DAMAGE);
			} catch (Exception ignore) {
				// this mob has no attack damage of its own
			}
		}
		damage = Math.max(2.0, Math.min(10.0, damage));
		Vec3d look = p.getRotationVec(1f);
		Vec3d at = p.getPos().add(0, 0.9, 0).add(look.x * 1.3, 0, look.z * 1.3);
		blast(mc, p, at, 1.6, (float) damage, 0.6);
	}

	/** U: switch baby mode. It changes the mob you are right now, or the next one you copy with M. */
	private void babyKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = keyDown(mc, GLFW.GLFW_KEY_U);
		boolean pressed = down && !uWas;
		uWas = down;
		if (!pressed) return;
		wantBaby = !wantBaby;
		if (mimicActive && mimicEntity instanceof MobEntity spare) {
			spare.setBaby(wantBaby);
			spare.calculateDimensions();
			mimicBaby = spare.isBaby();
			mimicW = spare.getWidth();
			mimicH = spare.getHeight();
			p.sendMessage(Text.literal(wantBaby ? (mimicBaby ? "Baby form" : "This mob has no baby form") : "Grown-up form"), true);
			return;
		}
		p.sendMessage(Text.literal("Baby mode: " + (wantBaby ? "ON" : "OFF") + " (used by the next mob you copy with M)"), true);
	}

	/** While you are a block or a mob, nearby mobs lose interest in you. Single player only. */
	private void calmMobs(MinecraftClient mc, ClientPlayerEntity p) {
		boolean calm = mimicActive || eff == Form.DISGUISE || eff == Form.CUBE;
		calmPlayer = calm ? p.getUuid() : null;
		if (!calm) return;
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		final java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			for (MobEntity mob : sp.getServerWorld().getEntitiesByClass(MobEntity.class, sp.getBoundingBox().expand(32.0), m -> m.getTarget() == sp)) {
				mob.setTarget(null);
				mob.setAttacker(null);
			}
		});
	}

	/** Records every flat face the mob's own model draws: four corners, each with a position and a texture spot. */
	private static final class Capture implements VertexConsumer {
		final java.util.ArrayList<float[]> verts = new java.util.ArrayList<>(); // x, y, z, u, v
		private float[] cur;

		@Override
		public VertexConsumer vertex(float x, float y, float z) {
			cur = new float[] {x, y, z, 0f, 0f, 255f, 255f, 255f};
			verts.add(cur);
			return this;
		}

		@Override
		public VertexConsumer color(int red, int green, int blue, int alpha) {
			if (cur != null) {
				cur[5] = red;
				cur[6] = green;
				cur[7] = blue;
			}
			return this;
		}

		@Override
		public VertexConsumer texture(float u, float v) {
			if (cur != null) {
				cur[3] = u;
				cur[4] = v;
			}
			return this;
		}

		@Override
		public VertexConsumer overlay(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer light(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer normal(float x, float y, float z) {
			return this;
		}
	}

	/**
	 * Lets the game draw a spare copy of the mob into a recorder instead of the screen. That gives the mob's real shape
	 * (already walking and turned the way you are), and the real texture gives each pixel its colour.
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private boolean captureTargets(MinecraftClient mc, ClientPlayerEntity p, int n) {
		if (mimicEntity == null || mimicTex == null) return false;
		try {
			NativeImage img = armorImage(mc, mimicTex);
			if (img == null) return false;
			Entity me = mimicEntity;
			me.setPosition(p.getX(), p.getY(), p.getZ());
			me.setYaw(p.getYaw());
			me.setPitch(p.getPitch());
			me.prevPitch = p.getPitch();
			if (me instanceof LivingEntity le) {
				le.bodyYaw = p.bodyYaw;
				le.prevBodyYaw = p.bodyYaw;
				le.headYaw = p.headYaw;
				le.prevHeadYaw = p.headYaw;
				le.age = p.age;
				le.limbAnimator.updateLimbs(p.limbAnimator.getSpeed(), 1f);
				if (mimicSwing > 0) { // left click: the mob's own attack animation
					le.handSwingProgress = (11 - mimicSwing) / 10f;
					le.lastHandSwingProgress = (10 - mimicSwing) / 10f;
				} else {
					le.handSwingProgress = 0f;
					le.lastHandSwingProgress = 0f;
				}
			}
			final Capture main = new Capture();
			final Capture wool = me instanceof SheepEntity ? new Capture() : null;
			final int[] layerNo = {0};
			VertexConsumerProvider provider = layer -> {
				int k = layerNo[0]++;
				if (k == 0) return main; // the mob's own body comes first
				if (k == 1 && wool != null) return wool; // a sheep's wool is drawn next
				return new Capture(); // armour and held items are ignored
			};
			var renderer = mc.getEntityRenderDispatcher().getRenderer(me);
			((net.minecraft.client.render.entity.EntityRenderer) renderer).render(me, me.getYaw(), 1f, new MatrixStack(), provider, 15728880);

			if (mimicSwing > 0) mimicSwing--;
			int mainQuads = main.verts.size() / 4;
			java.util.List<float[]> v = new java.util.ArrayList<>(main.verts.subList(0, mainQuads * 4));
			NativeImage woolImg = null;
			if (wool != null && wool.verts.size() >= 4) {
				woolImg = armorImage(mc, WOOL_TEX);
				if (woolImg != null) v.addAll(wool.verts.subList(0, (wool.verts.size() / 4) * 4));
			}
			int quads = v.size() / 4;
			if (quads < 4) return false;
			double[] cum = new double[quads];
			double sum = 0;
			for (int k = 0; k < quads; k++) {
				float[] a = v.get(4 * k), b2 = v.get(4 * k + 1), c = v.get(4 * k + 2), d = v.get(4 * k + 3);
				double d1x = c[0] - a[0], d1y = c[1] - a[1], d1z = c[2] - a[2];
				double d2x = d[0] - b2[0], d2y = d[1] - b2[1], d2z = d[2] - b2[2];
				double cx = d1y * d2z - d1z * d2y, cy = d1z * d2x - d1x * d2z, cz = d1x * d2y - d1y * d2x;
				sum += 0.5 * Math.sqrt(cx * cx + cy * cy + cz * cz);
				cum[k] = sum;
			}
			if (sum < 1e-4) return false;
			float size = (float) Math.min(6.0, Math.max(0.9, Math.sqrt(sum * 256.0 / n) * 1.25));
			for (int i = 0; i < n; i++) {
				double target = ((i * 0.414214) % 1.0) * sum;
				int lo = 0, hi = quads - 1;
				while (lo < hi) {
					int mid = (lo + hi) >>> 1;
					if (cum[mid] < target) lo = mid + 1;
					else hi = mid;
				}
				float[] a = v.get(4 * lo), b2 = v.get(4 * lo + 1), c = v.get(4 * lo + 2), d = v.get(4 * lo + 3);
				double s1 = (i * 0.618034) % 1.0, t1 = (i * 0.754877) % 1.0;
				double w0 = (1 - s1) * (1 - t1), w1 = s1 * (1 - t1), w2 = s1 * t1, w3 = (1 - s1) * t1;
				tx[i] = p.getX() + w0 * a[0] + w1 * b2[0] + w2 * c[0] + w3 * d[0];
				ty[i] = p.getY() + w0 * a[1] + w1 * b2[1] + w2 * c[1] + w3 * d[1];
				tz[i] = p.getZ() + w0 * a[2] + w1 * b2[2] + w2 * c[2] + w3 * d[2];
				double u = w0 * a[3] + w1 * b2[3] + w2 * c[3] + w3 * d[3];
				double vv = w0 * a[4] + w1 * b2[4] + w2 * c[4] + w3 * d[4];
				boolean isWool = lo >= mainQuads; // wool takes its colour from the dye
				NativeImage use = isWool ? woolImg : img;
				int w = use.getWidth(), h = use.getHeight();
				float tintR = isWool ? a[5] / 255f : 1f, tintG = isWool ? a[6] / 255f : 1f, tintB = isWool ? a[7] / 255f : 1f;
				int tu = MathHelper.clamp((int) (u * w), 0, w - 1), tv = MathHelper.clamp((int) (vv * h), 0, h - 1);
				int col = use.getColor(tu, tv); // ABGR
				if ((col >>> 24) < 128) {
					tsz[i] = 0f; // a see-through spot of the texture
				} else {
					mimicR[i] = (col & 255) / 255f * tintR;
					mimicG[i] = ((col >> 8) & 255) / 255f * tintG;
					mimicB[i] = ((col >> 16) & 255) / 255f * tintB;
					tsz[i] = size;
				}
			}
			return true;
		} catch (Exception ex) {
			ParticleFormClient.LOGGER.warn("Could not read the mob's model, using a simple shape instead", ex);
			mimicEntity = null;
			return false;
		}
	}

	/** Builds the mob out of your pixels where you stand, facing the way your body faces. */
	private void modelTargets(ClientPlayerEntity p, int n) {
		MobModel m = mimicModel;
		double yaw = Math.toRadians(p.bodyYaw);
		double fx = -Math.sin(yaw), fz = Math.cos(yaw);
		double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
		float lp = p.limbAnimator.getPos();
		float ls = Math.min(1f, p.limbAnimator.getSpeed());
		double swing = MathHelper.cos(lp * 0.6662f) * ls;
		float size = (float) Math.max(0.9, Math.sqrt(m.total / n) * 1.25);
		for (int i = 0; i < n; i++) {
			double[] q = m.parts[m.part(i)];
			double sx = q[3] - q[0], sy = q[4] - q[1], sz = q[5] - q[2];
			double ax = sy * sz, ay = sx * sz, az = sx * sy;
			double f = ((i * 0.236068) % 1.0) * (ax + ay + az);
			double u = (i * 0.618034) % 1.0, v = (i * 0.754877) % 1.0;
			double mx, my, mz;
			if (f < ax) { // the two sides
				mx = (i % 2 == 0) ? q[0] : q[3]; my = q[1] + u * sy; mz = q[2] + v * sz;
			} else if (f < ax + ay) { // top and bottom
				my = (i % 2 == 0) ? q[1] : q[4]; mx = q[0] + u * sx; mz = q[2] + v * sz;
			} else { // front and back
				mz = (i % 2 == 0) ? q[2] : q[5]; mx = q[0] + u * sx; my = q[1] + v * sy;
			}
			double angle = swing * q[11] * 0.8 + q[14]; // legs and arms swing about their joint
			if (angle != 0) {
				double c = Math.cos(angle), sn = Math.sin(angle);
				double dy = my - q[12], dz = mz - q[13];
				my = q[12] + dy * c - dz * sn;
				mz = q[13] + dz * c + dy * sn;
			}
			tx[i] = p.getX() + rx * (mx / 16.0) + fx * (mz / 16.0);
			ty[i] = p.getY() + (24.0 - my) / 16.0;
			tz[i] = p.getZ() + rz * (mx / 16.0) + fz * (mz / 16.0);
			tsz[i] = size;
		}
	}

	/** Spreads the pixels over the surface of a box so it looks built out of pixels. */
	private void shellTargets(Box b, int n) {
		double dx = b.getLengthX(), dy = b.getLengthY(), dz = b.getLengthZ();
		double ax = dy * dz, ay = dx * dz, az = dx * dy;
		double total = 2.0 * (ax + ay + az);
		float size = (float) Math.min(8.0, Math.max(0.9, Math.sqrt(total * 256.0 / n) * 1.1));
		for (int i = 0; i < n; i++) {
			double t = ((i * 0.414214) % 1.0) * total;
			double u = (i * 0.618034) % 1.0, v = (i * 0.754877) % 1.0;
			if (t < ax) {
				tx[i] = b.minX; ty[i] = b.minY + u * dy; tz[i] = b.minZ + v * dz;
			} else if (t < 2 * ax) {
				tx[i] = b.maxX; ty[i] = b.minY + u * dy; tz[i] = b.minZ + v * dz;
			} else if (t < 2 * ax + ay) {
				ty[i] = b.minY; tx[i] = b.minX + u * dx; tz[i] = b.minZ + v * dz;
			} else if (t < 2 * ax + 2 * ay) {
				ty[i] = b.maxY; tx[i] = b.minX + u * dx; tz[i] = b.minZ + v * dz;
			} else if (t < 2 * ax + 2 * ay + az) {
				tz[i] = b.minZ; tx[i] = b.minX + u * dx; ty[i] = b.minY + v * dy;
			} else {
				tz[i] = b.maxZ; tx[i] = b.minX + u * dx; ty[i] = b.minY + v * dy;
			}
			tsz[i] = size;
		}
	}

	/** V: scatter into pixels and dash forward. */
	private void dashKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = keyDown(mc, GLFW.GLFW_KEY_V);
		boolean pressed = down && !vWas;
		vWas = down;
		if (!pressed || actionCooldown > 0 || active == 0) return;
		scatter(1.1f);
		double yaw = Math.toRadians(p.getYaw());
		Vec3d v = p.getVelocity();
		p.setVelocity(v.x - Math.sin(yaw) * 1.2, Math.max(v.y, 0.12), v.z + Math.cos(yaw) * 1.2);
		actionCooldown = 25;
	}

	/** Kicks every pixel in a random direction. The spring pulls them back, so you re-form. */
	private void scatter(float power) {
		for (int i = 0; i < active; i++) {
			vx[i] += (rng.nextFloat() - .5f) * power;
			vy[i] += (rng.nextFloat() - .5f) * power;
			vz[i] += (rng.nextFloat() - .5f) * power;
		}
	}

	/** Landing hard in Swarm form splashes you: everything below your head bursts outwards, then pulls back. */
	private void slam(int n, float fallSpeed, double py) {
		float power = Math.min(1.2f, 0.4f + fallSpeed * 0.4f);
		for (int i = 0; i < n; i++) {
			if (ty[i] - py >= 1.45) continue; // the head stays together
			double a = i * 2.399963;
			float push = power * (0.3f + rng.nextFloat() * 0.5f);
			vx[i] += (float) Math.cos(a) * push;
			vz[i] += (float) Math.sin(a) * push;
		}
		slamTimer = SLAM_TICKS;
	}

	// ------------------------------------------------------------ pixel moves

	private void stopMoves() {
		burstTicks = spearTicks = stormTicks = grabTicks = 0;
		grabId = -1;
		shieldOn = squeezeOn = false;
		shieldAge = squeezeAge = 0;
		shieldHits.clear();
		shieldPlayer = null;
		cloudOut = false;
		defenceOn = false;
		guards.clear();
		guardHits.clear();
		guardPlayer = null;
	}

	/** Reads the move keys and keeps mines, explosions, the storm and the grab going. */
	private void updateMoves(MinecraftClient mc, ClientPlayerEntity p) {
		if (movesWorld != mc.world) { // a new world or dimension: old effects stay behind
			movesWorld = mc.world;
			mines.clear();
			debris.clear();
			suck.clear();
			pendingReturn = 0f;
			stopMoves();
		}
		if (form == Form.HUMAN || p.isSpectator() || !p.isAlive()) stopMoves();

		for (int k = 0; k < MOVE_KEYS.length; k++) {
			if (moveCooldown[k] > 0) moveCooldown[k]--;
			boolean down = mc.currentScreen == null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), MOVE_KEYS[k]);
			boolean pressed = down && !moveWas[k];
			moveWas[k] = down;
			if (pressed && !p.isSpectator() && p.isAlive()) useMove(mc, p, k);
		}

		// hold P to open the wheel of damaging moves; let go over a move to use it
		boolean wheelDown = mc.currentScreen == null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), WHEEL_KEY);
		if (wheelDown && !wheelWas && p.isAlive() && !p.isSpectator()) {
			if (form == Form.HUMAN || !haveForm || active <= 0) p.sendMessage(Text.literal("Turn into pixels first (G)"), true);
			else mc.setScreen(new WheelScreen());
		}
		wheelWas = wheelDown;

		updatePixels(mc, p);
		updateShieldSqueeze(mc, p);
		updateCloud(mc, p);
		updateDefence(mc, p);
		updateSteal(mc, p);
		updateFlyView(p);
		if (stormTicks > 0) updateStorm(mc, p);
		if (grabTicks > 0) updateGrab(mc, p);
		if (burstTicks > 0) burstTicks--;
		if (spearTicks > 0) spearTicks--;
		updateMines(mc, p);
		updateSuck(mc, p);

		java.util.Iterator<double[]> it = debris.iterator();
		while (it.hasNext()) {
			double[] d = it.next();
			if (--d[9] <= 0) {
				it.remove();
				continue;
			}
			d[0] += d[3]; d[1] += d[4]; d[2] += d[5];
			d[3] *= 0.9; d[5] *= 0.9;
			d[4] = d[4] * 0.9 - 0.02;
		}
	}

	private void useMove(MinecraftClient mc, ClientPlayerEntity p, int move) {
		if (moveCooldown[move] > 0) return;
		boolean pixels = form != Form.HUMAN && haveForm && active > 0;
		boolean cloneBlast = move == 0 && !copies.isEmpty();
		if (!pixels && !cloneBlast) {
			p.sendMessage(Text.literal("Turn into pixels first (G)"), true);
			return;
		}
		if (mc.getServer() == null) {
			p.sendMessage(Text.literal("Pixel moves work in single player only"), true);
			return;
		}
		if (!freeEnergy(p) && have() < MOVE_NEED[move]) {
			p.sendMessage(Text.literal("Not enough pixels for " + MOVE_NAMES[move] + " (needs " + (int) (MOVE_NEED[move] * 100) + "%)"), true);
			return;
		}
		boolean used = true;
		switch (move) {
			case 0 -> {
				int clones = copies.size();
				if (cloneBlast) cloneBlast(mc, p);
				if (pixels) {
					burstTicks = BURST_TICKS;
					p.swingHand(Hand.MAIN_HAND);
					blast(mc, p, p.getPos().add(0, 0.9, 0), 4.0, 6f, 1.0);
				}
				p.sendMessage(Text.literal(clones > 0 ? "Clone blast!" : "Pixel burst!"), true);
				moveCooldown[move] = 30;
			}
			case 1 -> {
				spear(mc, p);
				p.swingHand(Hand.MAIN_HAND);
				moveCooldown[move] = 25;
			}
			case 2 -> {
				stormTicks = STORM_TICKS;
				p.sendMessage(Text.literal("Pixel storm!"), true);
				moveCooldown[move] = 160;
			}
			case 3 -> {
				used = dropMine(p);
				if (used) moveCooldown[move] = 20;
			}
			default -> {
				used = grab(mc, p);
				if (used) moveCooldown[move] = 60;
			}
		}
		// the pixels a move uses leave your body only while it is running (see holdBody / holdArms)
	}

	private static boolean freeEnergy(ClientPlayerEntity p) {
		return p.isCreative() || p.isSpectator();
	}

	/** Everything that is currently out of your body, as a share of all your pixels (can go over 1). */
	private float outRaw() {
		return flightLoss + spentBody + spentFeet + ARM_SHARE * spentArms + holdBody + ARM_SHARE * holdArms + heartLoss + pendingReturn
			+ copies.size() * COPY_PIXELS + mines.size() * MINE_PIXELS + anchorPositions.size() * (1f / BLOCK_STEPS)
			+ (shieldOn ? shieldSlots / 20f : 0f) + cloudShare() + guardShare();
	}

	/** The share of your pixels that are free to use right now, 0 to 1. */
	private float have() {
		return freeMode ? 1f : MathHelper.clamp(1f - outRaw(), 0f, 1f);
	}

	/** Gives pixels back: whole body first, then feet, then hands. */
	private void refund(float g) {
		float t = Math.min(spentBody, g);
		spentBody -= t;
		g -= t;
		t = Math.min(spentFeet, g);
		spentFeet -= t;
		g -= t;
		t = Math.min(spentArms * ARM_SHARE, g);
		spentArms -= t / ARM_SHARE;
	}

	/** Hearts set how many pixels you can have. Lost pixels grow back slowly, or fast while you hold [. */
	private void updatePixels(MinecraftClient mc, ClientPlayerEntity p) {
		freeMode = freeEnergy(p);
		if (freeMode) {
			spentBody = spentFeet = spentArms = pendingReturn = heartLoss = 0f;
			holdBody = holdArms = 0f;
			lostRandom = lostFeet = lostArms = 0f;
			return;
		}
		// a running move holds some of your pixels, and gives them all back the moment it ends
		holdBody = (burstTicks > 0 ? 0.20f : 0f) + (stormTicks > 0 ? 0.30f : 0f) + (spearTicks > 0 ? 0.04f : 0f)
			+ (squeezeOn ? SQUEEZE_HOLD : 0f);
		holdArms = Math.min(1f, (spearTicks > 0 ? 0.6f : 0f) + (grabTicks > 0 ? 0.4f : 0f));
		heartLoss = 1f - MathHelper.clamp(p.getHealth() / Math.max(1f, p.getMaxHealth()), 0.1f, 1f);
		float rate = regenOn ? REGEN_CHANNEL : regenDelay <= 0 ? REGEN_SLOW : 0f;
		if (regenDelay > 0) regenDelay--;
		if (rate > 0f) {
			spentBody = Math.max(0f, spentBody - rate);
			spentFeet = Math.max(0f, spentFeet - rate);
			spentArms = Math.max(0f, spentArms - rate * 2f);
		}
		lostRandom = MathHelper.clamp(flightLoss + spentBody + holdBody + heartLoss + copies.size() * COPY_PIXELS + cloudShare() + guardShare(), 0f, 1f);
		lostFeet = MathHelper.clamp(spentFeet + mines.size() * MINE_PIXELS, 0f, 1f);
		lostArms = MathHelper.clamp(spentArms + holdArms, 0f, 1f);
	}

	/** Adds one flying pixel. */
	private void addSuck(double px, double py, double pz, float cr, float cg, float cb, float share, int kind) {
		if (suck.size() >= MAX_SUCK) {
			if (kind == 1) pendingReturn = Math.max(0f, pendingReturn - share);
			else if (kind == 0) refund(share);
			return;
		}
		suck.add(new double[] {px, py, pz, 0, 0, 0, cr, cg, cb, 0, share, kind});
	}

	/** Pixels of dead mobs near you fly into you. */
	private void updateSteal(MinecraftClient mc, ClientPlayerEntity p) {
		boolean pixels = form != Form.HUMAN && haveForm && !freeEnergy(p) && p.isAlive();
		stealPlayer = pixels ? p.getUuid() : null;
		double[] d;
		while ((d = deaths.poll()) != null) {
			if (!pixels) continue;
			float amount = (float) d[5];
			if (outRaw() - flightLoss > 0.02f) p.sendMessage(Text.literal("Absorbing pixels from the fallen mob"), true);
			for (int k = 0; k < 36; k++) {
				addSuck(d[0] + (rng.nextDouble() - .5) * d[3], d[1] + rng.nextDouble() * d[4], d[2] + (rng.nextDouble() - .5) * d[3],
					0.75f, 1f, 0.95f, amount / 36f, 0);
			}
		}
	}

	/** K: copies, mines and blocks turn into pixels that stream back into your body. */
	private void absorbAll(ClientPlayerEntity p) {
		recallCloud();
		pendingReturn += copies.size() * COPY_PIXELS + mines.size() * MINE_PIXELS;
		for (Copy c : copies) {
			if (c.n == 0) {
				pendingReturn = Math.max(0f, pendingReturn - COPY_PIXELS);
				continue;
			}
			int step = Math.max(1, c.n / 110);
			float share = COPY_PIXELS / ((c.n + step - 1) / step);
			for (int j = 0; j < c.n; j += step) addSuck(c.x[j], c.y[j], c.z[j], c.r[j], c.g[j], c.b[j], share, 1);
		}
		for (Mine mine : mines) {
			float share = MINE_PIXELS / mine.colors.length;
			for (float[] col : mine.colors) {
				addSuck(mine.pos.x + (rng.nextDouble() - .5) * 0.9, mine.pos.y + 0.05, mine.pos.z + (rng.nextDouble() - .5) * 0.9,
					col[0], col[1], col[2], share, 1);
			}
		}
		mines.clear();
		for (BlockPos at : anchorPositions) {
			for (int k = 0; k < 80 && active > 0; k++) {
				int i = rng.nextInt(active);
				addSuck(at.getX() + rng.nextDouble(), at.getY() + rng.nextDouble(), at.getZ() + rng.nextDouble(), r[i], g[i], b[i], 0f, 2);
			}
		}
	}

	/** Moves the flying pixels towards you. They give their pixels back when they arrive. */
	private void updateSuck(MinecraftClient mc, ClientPlayerEntity p) {
		if (suck.isEmpty()) {
			pendingReturn = 0f;
			return;
		}
		double gx = p.getX(), gy = p.getY() + 0.9, gz = p.getZ();
		java.util.Iterator<double[]> it = suck.iterator();
		while (it.hasNext()) {
			double[] s2 = it.next();
			s2[9] += 1;
			double dx = gx - s2[0], dy = gy - s2[1], dz = gz - s2[2];
			double dist = Math.max(0.001, Math.sqrt(dx * dx + dy * dy + dz * dz));
			if (dist < 0.5 || s2[9] > 75) {
				int kind = (int) s2[11];
				if (kind == 0) refund((float) s2[10]);
				else if (kind == 1) pendingReturn = Math.max(0f, pendingReturn - (float) s2[10]);
				it.remove();
				continue;
			}
			double pull = 0.02 + s2[9] * 0.0045;
			double flat = Math.max(0.001, Math.hypot(dx, dz));
			double swirl = 0.03 * Math.min(1.0, dist / 3.0);
			s2[3] = s2[3] * 0.85 + dx / dist * pull - dz / flat * swirl;
			s2[4] = s2[4] * 0.85 + dy / dist * pull;
			s2[5] = s2[5] * 0.85 + dz / dist * pull + dx / flat * swirl;
			s2[0] += s2[3];
			s2[1] += s2[4];
			s2[2] += s2[5];
		}
	}

	/** Gives you health back, on the world's side. Single player only. */
	private void heal(MinecraftClient mc, ClientPlayerEntity p, float amount) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp != null && sp.isAlive()) sp.heal(amount);
		});
	}

	/** Hold I for the shield, O to squeeze and [ to pull your pixels back in. Shield and squeeze use up pixels while held. */
	private void updateShieldSqueeze(MinecraftClient mc, ClientPlayerEntity p) {
		long window = mc.getWindow().getHandle();
		boolean sRaw = mc.currentScreen == null && InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_I);
		boolean qRaw = mc.currentScreen == null && InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_O);
		boolean sPressed = sRaw && !shieldWas, qPressed = qRaw && !squeezeWas;
		shieldWas = sRaw;
		squeezeWas = qRaw;
		boolean free = freeEnergy(p);
		boolean canUse = form != Form.HUMAN && haveForm && active > 0 && p.isAlive() && !p.isSpectator() && mc.getServer() != null;

		// ---- hold [ to pull your lost pixels back in
		boolean gRaw = mc.currentScreen == null && InputUtil.isKeyPressed(window, REGEN_KEY);
		boolean gPressed = gRaw && !regenWas;
		regenWas = gRaw;
		boolean pixelsUp = form != Form.HUMAN && haveForm && active > 0 && p.isAlive() && !p.isSpectator();
		regenOn = pixelsUp && gRaw && !free && !shieldOn && !defenceOn;
		if (gPressed && !pixelsUp && p.isAlive() && !p.isSpectator()) {
			p.sendMessage(Text.literal("Turn into pixels first (G)"), true);
		} else if (gPressed && pixelsUp && !free && defenceOn) {
			p.sendMessage(Text.literal("Turn the defence off (.) to refill"), true);
		} else if (gPressed && pixelsUp && !free) {
			p.sendMessage(Text.literal(outRaw() - flightLoss - heartLoss - cloudShare() - guardShare() - anchorPositions.size() / (float) BLOCK_STEPS > 0.01f
				|| p.getHealth() < p.getMaxHealth()
				? "Pulling your pixels back in..." : "Your pixels and health are already full"), true);
		}
		if (!regenOn) healTick = 0;
		if (regenOn) {
			regenDelay = 20;
			if (++healTick % HEAL_EVERY == 0) heal(mc, p, HEAL_AMOUNT); // pulling pixels in heals you too
			for (int k = 0; k < 4; k++) {
				double a = rng.nextDouble() * Math.PI * 2, rad = 2.0 + rng.nextDouble() * 2.2;
				addSuck(p.getX() + Math.cos(a) * rad, p.getY() + 0.05 + rng.nextDouble() * 0.6, p.getZ() + Math.sin(a) * rad,
					0.5f, 0.95f, 1f, 0f, 2);
			}
		}

		if ((sPressed || qPressed) && !canUse && p.isAlive() && !p.isSpectator()) {
			p.sendMessage(Text.literal(form == Form.HUMAN || !haveForm ? "Turn into pixels first (G)" : "Shield and squeeze work in single player only"), true);
		}

		// ---- shield
		if (shieldOn) {
			if (!sRaw || !canUse) shieldOn = false; // the wall's pixels flow back into you
		} else if (sPressed && canUse && !squeezeOn) {
			if (!free && have() < 0.10f) p.sendMessage(Text.literal("Not enough pixels for the shield (needs 10%)"), true);
			else {
				// the wall takes as many pixels as you can spare, up to 60%
				shieldSlots = Math.round(Math.min(SHIELD_SHARE, free ? SHIELD_SHARE : have()) * 20f);
				shieldOn = true;
				shieldAge = 0;
			}
		}

		// ---- squeeze: you only stand up again when there is room
		if (squeezeOn) {
			boolean keep = qRaw && canUse && (free || have() >= 0.03f) && !p.getAbilities().flying;
			if (!keep && (canStand(p) || !canUse)) {
				squeezeOn = false;
			} else if (!keep && !canStand(p)) {
				if (qPressed || sRaw) p.sendMessage(Text.literal("Not enough room to stand up"), true);
			}
		} else if (qPressed && canUse && !shieldOn) {
			if (!free && have() < 0.06f) p.sendMessage(Text.literal("Not enough pixels to squeeze (needs 6%)"), true);
			else if (p.getAbilities().flying) p.sendMessage(Text.literal("Land first to squeeze"), true);
			else {
				squeezeOn = true;
				squeezeAge = 0;
			}
		}

		if (shieldOn) {
			shieldAge++;
			runShield(mc, p);
		} else {
			shieldAge = 0;
			if (p.getUuid().equals(shieldPlayer)) shieldPlayer = null;
		}
		if (squeezeOn) {
			squeezeAge++;
			if (qRaw) regenDelay = 60;
			squeezeDoors(mc, p, free);
		} else {
			squeezePass = 0;
		}

		// arrows the shield stopped: pixels fly off the wall (it costs nothing extra)
		double[] hit;
		while ((hit = shieldHits.poll()) != null) {
			for (int k = 0; k < 14 && active > 0; k++) {
				int i = rng.nextInt(active);
				addDebris(hit[0], hit[1], hit[2], r[i], g[i], b[i], 0.3);
			}
		}
	}

	/** Walk into a closed door or gate while squeezing and your pixels stream under it to the other side. */
	private void squeezeDoors(MinecraftClient mc, ClientPlayerEntity p, boolean free) {
		MinecraftServer server = mc.getServer();
		if (server == null || !mc.options.forwardKey.isPressed() || mc.currentScreen != null) {
			squeezePass = 0;
			return;
		}
		double yaw = Math.toRadians(p.getYaw());
		double fx = -Math.sin(yaw), fz = Math.cos(yaw);
		double dx = 0, dz = 0;
		if (Math.abs(fx) > Math.abs(fz)) dx = Math.signum(fx);
		else dz = Math.signum(fz);
		BlockPos door = BlockPos.ofFloored(p.getX() + dx * 0.9, p.getY() + 0.1, p.getZ() + dz * 0.9);
		BlockState st = mc.world.getBlockState(door);
		boolean closed = (st.isIn(BlockTags.DOORS) || st.isIn(BlockTags.FENCE_GATES))
			&& st.contains(Properties.OPEN) && !st.get(Properties.OPEN);
		final double destX = door.getX() + 0.5 + dx, destY = p.getY(), destZ = door.getZ() + 0.5 + dz;
		boolean room = closed && p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(destX - p.getX(), 0, destZ - p.getZ()));
		if (!room || (!free && have() < 0.05f)) {
			squeezePass = 0;
			return;
		}
		if (++squeezePass < 10) return; // push against the door for half a second
		squeezePass = 0;
		final java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			sp.requestTeleport(destX, destY, destZ);
			sp.fallDistance = 0f;
		});
		scatter(0.5f);
		p.sendMessage(Text.literal("Squeezed through the door"), true);
	}

	/** Is there room for your whole standing body here? */
	private static boolean canStand(ClientPlayerEntity p) {
		Box standing = new Box(p.getX() - 0.3, p.getY(), p.getZ() - 0.3, p.getX() + 0.3, p.getY() + 1.8, p.getZ() + 0.3);
		return p.getWorld().isSpaceEmpty(p, standing);
	}

	/** On the world's side: shots coming at the wall vanish, and mobs touching it are pushed back. */
	private void runShield(MinecraftClient mc, ClientPlayerEntity p) {
		double yaw = Math.toRadians(p.getYaw());
		final double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -Math.cos(yaw), rz = -Math.sin(yaw);
		shieldFwdX = fx;
		shieldFwdZ = fz;
		shieldPlayer = p.getUuid();
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		final java.util.UUID id = p.getUuid();
		final Vec3d base = p.getPos();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			Box area = new Box(base.x - 3.8, base.y - 0.5, base.z - 3.8, base.x + 3.8, base.y + 3.0, base.z + 3.8);
			for (ProjectileEntity shot : sp.getServerWorld().getEntitiesByClass(ProjectileEntity.class, area,
					e -> e.getOwner() != sp)) {
				Vec3d rel = shot.getPos().subtract(base);
				double along = rel.x * fx + rel.z * fz, side = rel.x * rx + rel.z * rz;
				Vec3d v = shot.getVelocity();
				if (along > 0.4 && along < 3.6 && Math.abs(side) < 1.6 && rel.y > -0.5 && rel.y < 2.9
						&& v.x * fx + v.z * fz < 0) {
					shieldHits.add(new double[] {shot.getX(), shot.getY(), shot.getZ()});
					shot.discard();
				}
			}
			for (MobEntity mob : sp.getServerWorld().getEntitiesByClass(MobEntity.class, area,
					m -> m.isAlive() && !isPet(m, sp))) {
				Vec3d rel = mob.getPos().subtract(base);
				double along = rel.x * fx + rel.z * fz, side = rel.x * rx + rel.z * rz;
				if (along > 0.2 && along < 1.9 && Math.abs(side) < 1.5) {
					mob.addVelocity(fx * 0.3, 0.04, fz * 0.3);
					mob.velocityModified = true;
				}
			}
		});
	}

	/** The wheel: hold P, move the mouse towards a move, let go. */
	private static final class WheelScreen extends Screen {
		private int hover = -1;

		WheelScreen() {
			super(Text.literal("Pixel moves"));
		}

		@Override
		public boolean shouldPause() {
			return false;
		}

		private int slotAt(int mx, int my) {
			int dx = mx - width / 2, dy = my - height / 2;
			if (Math.hypot(dx, dy) < 18) return -1;
			if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? 1 : 3;
			return dy > 0 ? 2 : 0;
		}

		@Override
		public void render(DrawContext c, int mx, int my, float delta) {
			ParticleSwarm s = ParticleSwarm.instance;
			int cx = width / 2, cy = height / 2;
			hover = slotAt(mx, my);
			c.fill(0, 0, width, height, 0x66000000);
			int[][] spot = {{0, -62}, {88, 0}, {0, 62}, {-88, 0}};
			for (int k = 0; k < WHEEL_MOVES.length; k++) {
				int move = WHEEL_MOVES[k];
				int bx = cx + spot[k][0] - 40, by = cy + spot[k][1] - 17;
				boolean cooling = s != null && s.moveCooldown[move] > 0;
				boolean poor = s != null && MinecraftClient.getInstance().player != null
					&& !freeEnergy(MinecraftClient.getInstance().player) && s.have() < MOVE_NEED[move];
				int back = k == hover ? 0xEE2A7FA8 : 0xCC101820;
				c.fill(bx - 1, by - 1, bx + 81, by + 35, k == hover ? 0xFF8FE3FF : 0xFF3A4A58);
				c.fill(bx, by, bx + 80, by + 34, back);
				int colour = poor ? 0xFFFF6B6B : cooling ? 0xFF9AA5AE : 0xFFFFFFFF;
				c.drawCenteredTextWithShadow(textRenderer, Text.literal(MOVE_NAMES[move]), bx + 40, by + 7, colour);
				String note = poor ? "not enough pixels" : cooling ? "recharging" : "uses " + (int) (MOVE_NEED[move] * 100) + "% pixels";
				c.drawCenteredTextWithShadow(textRenderer, Text.literal(note), bx + 40, by + 20, colour);
			}
			c.fill(cx - 3, cy - 3, cx + 3, cy + 3, 0xFFFFFFFF);
			c.drawCenteredTextWithShadow(textRenderer, Text.literal("Let go of " + WHEEL_KEY_NAME + " to use. Esc cancels."), cx, cy + 96, 0xFFCCCCCC);
		}

		@Override
		public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
			if (keyCode == WHEEL_KEY) {
				int pick = hover;
				MinecraftClient mc = MinecraftClient.getInstance();
				mc.setScreen(null);
				ParticleSwarm s = ParticleSwarm.instance;
				if (pick >= 0 && s != null && mc.player != null) s.useMove(mc, mc.player, WHEEL_MOVES[pick]);
				return true;
			}
			return super.keyReleased(keyCode, scanCode, modifiers);
		}
	}

	// ------------------------------------------------------- nanobots

	private float cloudShare() {
		return cloudOut ? BOTS_SHARE : 0f;
	}

	/** Reads the key, steers the nanobots towards your crosshair and lets them attack. */
	private void updateCloud(MinecraftClient mc, ClientPlayerEntity p) {
		boolean botsDown = keyDown(mc, BOTS_KEY);
		boolean botsPressed = botsDown && !botsWas;
		botsWas = botsDown;

		if (botsPressed && p.isAlive() && !p.isSpectator()) {
			if (form == Form.HUMAN || !haveForm || active <= 0) {
				p.sendMessage(Text.literal("Turn into pixels first (G)"), true);
			} else if (mc.getServer() == null) {
				p.sendMessage(Text.literal("Nanobots work in single player only"), true);
			} else if (cloudOut) {
				recallCloud();
				p.sendMessage(Text.literal("Pixels coming back"), true);
			} else if (!freeEnergy(p) && have() < BOTS_SHARE) {
				p.sendMessage(Text.literal("Not enough pixels (needs " + (int) (BOTS_SHARE * 100) + "%)"), true);
			} else {
				sendCloud(p);
				p.sendMessage(Text.literal("Nanobots sent - aim to steer, hold ' to attack"), true);
			}
		}
		if (!cloudOut) return;

		cloudAge++;
		cloudAttack = keyDown(mc, ATTACK_KEY);

		// where you are pointing: a mob if one is under the crosshair, otherwise the block or the empty air
		Vec3d eye = p.getEyePos();
		Vec3d look = p.getRotationVec(1f);
		Vec3d far = p.raycast(CLOUD_RANGE, 1f, false).getPos();
		Vec3d aim = far.subtract(look.multiply(0.4));
		double nearest = Double.MAX_VALUE;
		for (MobEntity mob : mc.world.getEntitiesByClass(MobEntity.class, new Box(eye, far).expand(1.0),
				m -> m.isAlive() && !isPet(m, p))) {
			if (mob.getBoundingBox().expand(0.5).raycast(eye, far).isPresent() && mob.squaredDistanceTo(p) < nearest) {
				nearest = mob.squaredDistanceTo(p);
				aim = mob.getBoundingBox().getCenter();
			}
		}

		Vec3d to = aim.subtract(cloudAt);
		double len = to.length();
		if (len > 0.001) {
			double step = Math.min(len * 0.3, 1.1);
			cloudAt = cloudAt.add(to.multiply(step / len));
		}

		if (cloudAttack && cloudAge % 10 == 0) {
			blast(mc, p, cloudAt, 2.0, BITE_DAMAGE, 0.15);
			for (int k = 0; k < 14; k++) {
				int i = rng.nextInt(BOTS_COUNT);
				addDebris(cp[i][0], cp[i][1], cp[i][2], 0.6f, 0.95f, 1f, 0.25);
			}
		}
		moveCloud();
	}

	/** Your pixels leave your body and gather into the cloud. */
	private void sendCloud(ClientPlayerEntity p) {
		cloudOut = true;
		cloudAge = 0;
		cloudAt = p.getPos().add(0, 1.0, 0).add(p.getRotationVec(1f));
		for (int k = 0; k < BOTS_COUNT; k++) {
			int i = rng.nextInt(active);
			cp[k][0] = cOld[k][0] = x[i];
			cp[k][1] = cOld[k][1] = y[i];
			cp[k][2] = cOld[k][2] = z[i];
			cv[k][0] = cv[k][1] = cv[k][2] = 0;
			cc[k][0] = r[i];
			cc[k][1] = g[i];
			cc[k][2] = b[i];
		}
	}

	/** The sent pixels stream back into your body. */
	private void recallCloud() {
		if (!cloudOut) return;
		cloudOut = false;
		int step = 2;
		int count = (BOTS_COUNT + step - 1) / step;
		pendingReturn += BOTS_SHARE;
		for (int k = 0; k < BOTS_COUNT; k += step) {
			addSuck(cp[k][0], cp[k][1], cp[k][2], cc[k][0], cc[k][1], cc[k][2], BOTS_SHARE / count, 1);
		}
	}

	/** Small fast machines circling on their own tilted paths; tighter and faster when attacking. */
	private void moveCloud() {
		for (int i = 0; i < BOTS_COUNT; i++) {
			double f = (i * 0.618034) % 1.0, f2 = (i * 0.754877) % 1.0, f3 = (i * 0.569840) % 1.0;
			double spin = cloudAge * (0.16 + f2 * 0.22) * (cloudAttack ? 2.2 : 1.0) * (i % 2 == 0 ? 1 : -1);
			double ang = i * 2.399963 + spin;
			double rad = (0.2 + f * 0.7) * (cloudAttack ? 0.65 + 0.35 * Math.sin(cloudAge * 0.9 + i) : 1.0);
			double gx = cloudAt.x + Math.cos(ang) * rad;
			double gy = cloudAt.y + Math.sin(ang + f3 * 6.283) * rad * 0.65;
			double gz = cloudAt.z + Math.sin(ang) * rad;
			double pull = 0.16 + f3 * 0.14;
			double[] at = cp[i], v = cv[i];
			cOld[i][0] = at[0];
			cOld[i][1] = at[1];
			cOld[i][2] = at[2];
			v[0] = v[0] * 0.55 + (gx - at[0]) * pull;
			v[1] = v[1] * 0.55 + (gy - at[1]) * pull;
			v[2] = v[2] * 0.55 + (gz - at[2]) * pull;
			at[0] += v[0];
			at[1] += v[1];
			at[2] += v[2];
		}
	}

	private void drawCloud(MatrixStack matrices, Vec3d cam, float delta) {
		if (!cloudOut) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);
		for (int i = 0; i < BOTS_COUNT; i++) {
			float cx = (float) (cOld[i][0] + (cp[i][0] - cOld[i][0]) * delta - cam.x);
			float cy = (float) (cOld[i][1] + (cp[i][1] - cOld[i][1]) * delta - cam.y);
			float cz = (float) (cOld[i][2] + (cp[i][2] - cOld[i][2]) * delta - cam.z);
			// a few nanobots blink blue
			boolean glint = (i + cloudAge / 3) % 11 == 0;
			float shade = (0.82f + 0.18f * (i % 5) / 4f) * light;
			cube(buf, m, cx, cy, cz, 0.026f,
				glint ? 0.5f : cc[i][0] * shade, glint ? 0.95f : cc[i][1] * shade, glint ? 1f : cc[i][2] * shade);
		}
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	// ------------------------------------------------------- the nanobot defence

	private float guardShare() {
		return guards.size() * GUARD_SHARE;
	}

	/** . turns the defence on or off. Walls fly to wherever an attack comes from, and each blocked hit costs pixels. */
	private void updateDefence(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = keyDown(mc, DEFENCE_KEY);
		boolean pressed = down && !defenceWas;
		defenceWas = down;
		boolean free = freeEnergy(p);
		boolean pixels = form != Form.HUMAN && haveForm && active > 0 && p.isAlive() && !p.isSpectator();

		if (pressed && p.isAlive() && !p.isSpectator()) {
			if (!pixels) {
				p.sendMessage(Text.literal("Turn into pixels first (G)"), true);
			} else if (mc.getServer() == null) {
				p.sendMessage(Text.literal("The defence works in single player only"), true);
			} else if (defenceOn) {
				defenceOn = false;
				p.sendMessage(Text.literal("Defence off"), true);
			} else if (!free && have() < GUARD_SHARE + 0.02f) {
				p.sendMessage(Text.literal("Not enough pixels for the defence (needs 10%)"), true);
			} else {
				defenceOn = true;
				defenceAge = 0;
				chargedAt.clear();
				p.sendMessage(Text.literal("Nanobot defence on"), true);
			}
		}

		if (defenceOn) {
			defenceAge++;
			// it stops when there is not enough left to build a wall
			if (!free && have() + guardShare() < GUARD_SHARE) {
				defenceOn = false;
				p.sendMessage(Text.literal("Out of pixels - defence off"), true);
			}
		}
		boolean canBlock = defenceOn && pixels && mc.getServer() != null
			&& (free || !guards.isEmpty() || have() >= GUARD_SHARE);
		if (canBlock) guardPlayer = p.getUuid();
		else if (p.getUuid().equals(guardPlayer)) guardPlayer = null;

		Vec3d feet = p.getPos();
		double[] hit;
		while ((hit = guardHits.poll()) != null) {
			if (!defenceOn || !pixels) continue;
			Guard wall = raiseGuard(p, new Vec3d(hit[0], hit[1], hit[2]));
			if (wall == null) continue;
			// being hit is what costs pixels (a mob touching you again and again only counts now and then)
			Integer last = chargedAt.get((int) hit[3]);
			boolean charge = !free && (last == null || defenceAge - last >= SAME_HIT_TICKS);
			if (charge) {
				chargedAt.put((int) hit[3], defenceAge);
				spentBody = Math.min(1f, spentBody + DEFENCE_HIT_COST);
				regenDelay = Math.max(regenDelay, 60);
			}
			// sparks where the attack strikes the wall
			for (int k = 0; k < 18; k++) {
				addDebris(feet.x + wall.dir.x * 1.35, feet.y + 1.1 + wall.dir.y, feet.z + wall.dir.z * 1.35, 0.55f, 0.95f, 1f, 0.35);
			}
			double yaw = Math.toRadians(p.getYaw());
			double ahead = -Math.sin(yaw) * wall.dir.x + Math.cos(yaw) * wall.dir.z;
			double right = -Math.cos(yaw) * wall.dir.x - Math.sin(yaw) * wall.dir.z;
			String side = Math.abs(ahead) >= Math.abs(right) ? (ahead > 0 ? "in front" : "behind") : (right > 0 ? "on your right" : "on your left");
			p.sendMessage(Text.literal("Nanobots blocked an attack " + side
				+ (charge ? " (-" + Math.round(DEFENCE_HIT_COST * 100) + "% pixels)" : "")), true);
		}

		// arrows and fireballs on their way: send the wall out early so it is there to meet them
		if (canBlock) {
			for (ProjectileEntity shot : mc.world.getEntitiesByClass(ProjectileEntity.class, p.getBoundingBox().expand(7.0),
					s -> s.isAlive() && s.getOwner() != p)) {
				Vec3d motion = shot.getPos().subtract(shot.prevX, shot.prevY, shot.prevZ);
				Vec3d toYou = p.getBoundingBox().getCenter().subtract(shot.getPos());
				if (motion.lengthSquared() > 0.1 && motion.normalize().dotProduct(toYou.normalize()) > 0.9) {
					raiseGuard(p, shot.getPos());
				}
			}
		}

		java.util.Iterator<Guard> it = guards.iterator();
		while (it.hasNext()) {
			Guard wall = it.next();
			wall.age++;
			if (wall.age > GUARD_STAY + GUARD_BACK) {
				it.remove(); // home again
				continue;
			}
			moveGuard(wall, wall.age > GUARD_STAY || !defenceOn);
		}
	}

	/** Sends a wall towards a threat. A wall already facing that way just stays out longer. */
	private Guard raiseGuard(ClientPlayerEntity p, Vec3d threat) {
		Vec3d to = threat.subtract(p.getPos().add(0, 1.1, 0));
		double flat = Math.hypot(to.x, to.z);
		double high = MathHelper.clamp(to.y / Math.max(0.5, to.length()), -0.5, 0.8);
		double yaw = Math.toRadians(p.getYaw());
		double fx = flat < 0.05 ? -Math.sin(yaw) : to.x / flat, fz = flat < 0.05 ? Math.cos(yaw) : to.z / flat;
		double level = Math.sqrt(1.0 - high * high);
		Vec3d dir = new Vec3d(fx * level, high, fz * level);

		Guard oldest = null;
		for (Guard wall : guards) {
			if (wall.dir.dotProduct(dir) > 0.75) {
				wall.dir = dir;
				wall.age = Math.min(wall.age, 4);
				return wall;
			}
			if (oldest == null || wall.age > oldest.age) oldest = wall;
		}
		if (guards.size() >= MAX_GUARDS || (!freeEnergy(p) && have() < GUARD_SHARE)) {
			if (oldest == null) return null;
			oldest.dir = dir; // swing the oldest wall round
			oldest.age = 0;
			return oldest;
		}
		Guard wall = new Guard();
		wall.dir = dir;
		for (int k = 0; k < GUARD_BOTS; k++) {
			int i = rng.nextInt(active);
			wall.home[k][0] = x[i] - p.getX();
			wall.home[k][1] = y[i] - p.getY();
			wall.home[k][2] = z[i] - p.getZ();
			for (int a = 0; a < 3; a++) wall.at[k][a] = wall.old[k][a] = wall.home[k][a];
			wall.colour[k][0] = r[i];
			wall.colour[k][1] = g[i];
			wall.colour[k][2] = b[i];
		}
		guards.add(wall);
		return wall;
	}

	/** Pixels race out to form a curved disc facing the threat, then stream back into your body. */
	private void moveGuard(Guard wall, boolean goingHome) {
		Vec3d d = wall.dir;
		Vec3d side = d.crossProduct(new Vec3d(0, 1, 0)).normalize();
		Vec3d up = side.crossProduct(d).normalize();
		for (int k = 0; k < GUARD_BOTS; k++) {
			double f = (k + 0.5) / GUARD_BOTS, f3 = (k * 0.569840) % 1.0;
			double gx, gy, gz;
			if (goingHome) {
				gx = wall.home[k][0];
				gy = wall.home[k][1];
				gz = wall.home[k][2];
			} else {
				double ang = k * 2.399963 + wall.age * 0.05;
				double rad = Math.sqrt(f) * 0.95;
				double out = 1.35 - rad * rad * 0.35 + Math.sin(wall.age * 0.7 + k * 0.4) * 0.04;
				double u = Math.cos(ang) * rad, v = Math.sin(ang) * rad;
				gx = d.x * out + side.x * u + up.x * v;
				gy = 1.1 + d.y * out + side.y * u + up.y * v;
				gz = d.z * out + side.z * u + up.z * v;
			}
			// each pixel has its own speed, so you can see them stream out and back
			double pull = goingHome ? 0.18 + f3 * 0.22 : 0.35 + f3 * 0.35;
			double[] at = wall.at[k];
			for (int a = 0; a < 3; a++) wall.old[k][a] = at[a];
			at[0] += (gx - at[0]) * pull;
			at[1] += (gy - at[1]) * pull;
			at[2] += (gz - at[2]) * pull;
		}
	}

	/** The walls, plus a small ring of bots on patrol so you can see the defence is on. */
	private void drawDefence(MinecraftClient mc, MatrixStack matrices, Vec3d cam, float delta) {
		if ((!defenceOn && guards.isEmpty()) || mc.player == null || !haveForm) return;
		Vec3d feet = mc.player.getLerpedPos(delta);
		double bx = feet.x - cam.x, by = feet.y - cam.y, bz = feet.z - cam.z;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);
		for (Guard wall : guards) {
			for (int k = 0; k < GUARD_BOTS; k++) {
				double[] at = wall.at[k], old = wall.old[k];
				boolean glint = (k + wall.age) % 6 == 0;
				cube(buf, m, (float) (bx + old[0] + (at[0] - old[0]) * delta), (float) (by + old[1] + (at[1] - old[1]) * delta),
					(float) (bz + old[2] + (at[2] - old[2]) * delta), 0.04f,
					glint ? 0.5f : wall.colour[k][0] * light, glint ? 0.95f : wall.colour[k][1] * light, glint ? 1f : wall.colour[k][2] * light);
			}
		}
		if (defenceOn) {
			double time = defenceAge + delta;
			for (int k = 0; k < RING_BOTS; k++) {
				double ang = k * Math.PI * 2 / RING_BOTS + time * 0.09;
				double bob = Math.sin(time * 0.15 + k * 0.9) * 0.18;
				cube(buf, m, (float) (bx + Math.cos(ang) * 0.95), (float) (by + 0.45 + bob), (float) (bz + Math.sin(ang) * 0.95),
					0.025f, 0.5f, 0.95f, 1f);
			}
		}
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	/** True while a key is held, or for one tick after its menu button is clicked. */
	private static boolean keyDown(MinecraftClient mc, int key) {
		return mc.currentScreen == null && (tapKey == key || InputUtil.isKeyPressed(mc.getWindow().getHandle(), key));
	}

	/** The Pixel Morph menu: pick a form, use a move or an action, or look up the controls. */
	private static final class MenuScreen extends Screen {
		private static final String[][] CONTROLS = {
			{MENU_KEY_NAME + ": this menu", "G: next form", "H: human", "R: burst / clone blast", "X: spear",
				"Z: storm", "C: mine", "Y: grab", "Hold P: move wheel", "Hold I: shield", "Hold O: squeeze",
				", (comma): nanobots", ". (period): defence"},
			{"Hold [: heal and refill", "J: leave a block", "K: recall all", "B: teleport to block", "N: pixel copy",
				"M: copy a mob", "U: baby mode", "V: dash", "Hold ;: pixel bridge", "]: change size", "Hold ': swarm attack"}};
		private boolean controls;

		MenuScreen() {
			super(Text.literal("Pixel Morph"));
		}

		@Override
		public boolean shouldPause() {
			return false;
		}

		private int top() {
			return height / 2 - 110;
		}

		@Override
		protected void init() {
			int cx = width / 2, y = top();
			if (controls) {
				button("Back", cx - 123, y + 198, 120, () -> flip());
				button("Close", cx + 3, y + 198, 120, () -> close());
				return;
			}
			Form[] forms = {Form.HUMAN, Form.SWARM, Form.CUBE};
			String[] formNames = {"Human", "Swarm", "Block"};
			for (int k = 0; k < forms.length; k++) {
				Form next = forms[k];
				button(formNames[k], cx - 123 + k * 83, y + 28, 80, () -> run((s, mc) -> s.setForm(mc.player, next)));
			}
			for (int k = 0; k < MOVE_NAMES.length; k++) {
				int move = k;
				button(MOVE_NAMES[k], cx - 123 + (k % 3) * 83, y + 66 + (k / 3) * 22, 80,
					() -> run((s, mc) -> s.useMove(mc, mc.player, move)));
			}
			String[] actions = {"Recall all", "Pixel copy", "Dash", "Teleport", "Change size", "Baby mode", "Nanobots", "Defence"};
			int[] keys = {GLFW.GLFW_KEY_K, GLFW.GLFW_KEY_N, GLFW.GLFW_KEY_V, GLFW.GLFW_KEY_B,
				GLFW.GLFW_KEY_RIGHT_BRACKET, GLFW.GLFW_KEY_U, BOTS_KEY, DEFENCE_KEY};
			for (int k = 0; k < actions.length; k++) {
				int key = keys[k];
				boolean needsPixels = key != GLFW.GLFW_KEY_K; // recall also works in human form
				button(actions[k], cx - 123 + (k % 3) * 83, y + 126 + (k / 3) * 22, 80, () -> run((s, mc) -> {
					if (needsPixels && s.form == Form.HUMAN) {
						mc.player.sendMessage(Text.literal("Turn into pixels first (G)"), true);
					} else {
						queuedKey = key;
					}
				}));
			}
			button("Controls", cx - 123, y + 198, 120, () -> flip());
			button("Close", cx + 3, y + 198, 120, () -> close());
		}

		private void button(String label, int x, int y, int w, Runnable action) {
			addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> action.run()).dimensions(x, y, w, 20).build());
		}

		private void flip() {
			controls = !controls;
			clearAndInit();
		}

		/** Closes the menu, then does what the button says. */
		private void run(java.util.function.BiConsumer<ParticleSwarm, MinecraftClient> action) {
			MinecraftClient mc = MinecraftClient.getInstance();
			mc.setScreen(null);
			ParticleSwarm s = ParticleSwarm.instance;
			if (s != null && mc.player != null && mc.player.isAlive() && !mc.player.isSpectator()) action.accept(s, mc);
		}

		@Override
		public void renderBackground(DrawContext c, int mx, int my, float delta) {
			int cx = width / 2, y = top();
			c.fill(0, 0, width, height, 0x55000000);
			c.fill(cx - 159, y - 5, cx + 159, y + 224, 0xFF3A4A58);
			c.fill(cx - 158, y - 4, cx + 158, y + 223, 0xEE101820);
		}

		@Override
		public void render(DrawContext c, int mx, int my, float delta) {
			super.render(c, mx, my, delta);
			int cx = width / 2, y = top();
			c.drawCenteredTextWithShadow(textRenderer, Text.literal(controls ? "Controls" : "Pixel Morph"), cx, y + 3, 0xFF8FE3FF);
			if (controls) {
				for (int col = 0; col < CONTROLS.length; col++) {
					for (int k = 0; k < CONTROLS[col].length; k++) {
						c.drawTextWithShadow(textRenderer, Text.literal(CONTROLS[col][k]), cx - 148 + col * 156, y + 24 + k * 12, 0xFFFFFFFF);
					}
				}
				return;
			}
			c.drawCenteredTextWithShadow(textRenderer, Text.literal("Form"), cx, y + 17, 0xFF9AA5AE);
			c.drawCenteredTextWithShadow(textRenderer, Text.literal("Moves"), cx, y + 55, 0xFF9AA5AE);
			c.drawCenteredTextWithShadow(textRenderer, Text.literal("Actions"), cx, y + 115, 0xFF9AA5AE);
		}

		@Override
		public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
			if (keyCode == MENU_KEY) {
				close();
				return true;
			}
			return super.keyPressed(keyCode, scanCode, modifiers);
		}
	}

	/** The survival flight bar, above the hotbar. The pixels bar has been removed. */
	private void drawEnergyBar(DrawContext context) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.player == null || mc.options.hudHidden || !haveForm || form == Form.HUMAN) return;
		int w = context.getScaledWindowWidth(), h = context.getScaledWindowHeight();
		int x = w / 2 - 91, y = h - 62, len = 90;
		if (!freeEnergy(mc.player) && (flightLoss > 0f || mc.player.getAbilities().flying)) {
			int x2 = w / 2 + 1;
			context.fill(x2 - 1, y - 1, x2 + len + 1, y + 6, 0xFF000000);
			context.fill(x2, y, x2 + len, y + 5, 0xFF1B2630);
			context.fill(x2, y, x2 + (int) (len * (1f - flightLoss)), y + 5, 0xFFD6E6FF);
			context.drawText(mc.textRenderer, "Flight", x2, y - 10, 0xFFFFFFFF, true);
		}
	}

	/** Your own pets are never hurt or moved. */
	private static boolean isPet(MobEntity mob, PlayerEntity owner) {
		return mob instanceof TameableEntity pet && pet.isOwner(owner);
	}

	/** Runs something on every living mob in an area, on the world's side. */
	private void onMobs(MinecraftClient mc, ClientPlayerEntity p, Box area,
			java.util.function.BiConsumer<ServerPlayerEntity, MobEntity> action) {
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		final java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			for (MobEntity mob : sp.getServerWorld().getEntitiesByClass(MobEntity.class, area,
					m -> m.isAlive() && !isPet(m, sp))) {
				action.accept(sp, mob);
			}
		});
	}

	/** Damages a mob and knocks it away from a point. */
	private static void strike(ServerPlayerEntity sp, MobEntity mob, float damage, Vec3d from, double push) {
		if (!mob.damage(sp.getDamageSources().playerAttack(sp), damage)) return;
		double ax = mob.getX() - from.x, az = mob.getZ() - from.z;
		double len = Math.max(0.1, Math.hypot(ax, az));
		mob.addVelocity(ax / len * push, 0.3, az / len * push);
		mob.velocityModified = true;
	}

	/** Hurts every mob within a radius of a point. */
	private void blast(MinecraftClient mc, ClientPlayerEntity p, Vec3d at, double radius, float damage, double push) {
		onMobs(mc, p, new Box(at, at).expand(radius), (sp, mob) -> {
			if (mob.getBoundingBox().getCenter().squaredDistanceTo(at) <= radius * radius) {
				strike(sp, mob, damage, at, push);
			}
		});
	}

	private void addDebris(double px, double py, double pz, float cr, float cg, float cb, double power) {
		double ang = rng.nextDouble() * Math.PI * 2, up = rng.nextDouble() * 1.4 - 0.4;
		double speed = power * (0.35 + rng.nextDouble() * 0.65);
		debris.add(new double[] {px, py, pz, Math.cos(ang) * speed, up * speed, Math.sin(ang) * speed,
			cr, cg, cb, 18 + rng.nextInt(14)});
		while (debris.size() > MAX_DEBRIS) debris.removeFirst();
	}

	/** Every pixel copy explodes, and is used up. */
	private void cloneBlast(MinecraftClient mc, ClientPlayerEntity p) {
		for (Copy c : copies) {
			if (c.n == 0) continue;
			double sx = 0, sy = 0, sz0 = 0;
			for (int i = 0; i < c.n; i++) {
				sx += c.x[i]; sy += c.y[i]; sz0 += c.z[i];
			}
			Vec3d mid = new Vec3d(sx / c.n, sy / c.n, sz0 / c.n);
			int step = Math.max(1, c.n / 450);
			for (int i = 0; i < c.n; i += step) {
				addDebris(c.x[i], c.y[i], c.z[i], c.r[i], c.g[i], c.b[i], 0.6);
			}
			blast(mc, p, mid, 3.5, 6f, 0.9);
		}
		copies.clear();
	}

	/** A line of pixels shoots where you look and pierces every mob on the way. Walls stop it. */
	private void spear(MinecraftClient mc, ClientPlayerEntity p) {
		Vec3d eye = p.getEyePos();
		Vec3d far = p.raycast(SPEAR_RANGE, 1f, false).getPos();
		spearStart = eye.add(0, -0.35, 0);
		spearEnd = far;
		spearTicks = SPEAR_TICKS;
		onMobs(mc, p, new Box(eye, far).expand(1.0), (sp, mob) -> {
			Box body = mob.getBoundingBox().expand(0.5);
			if (body.contains(eye) || body.raycast(eye, far).isPresent()) strike(sp, mob, 7f, eye, 1.1);
		});
		p.sendMessage(Text.literal("Pixel spear!"), true);
	}

	/** The whirlwind pulls mobs in and hurts the close ones twice a second. */
	private void updateStorm(MinecraftClient mc, ClientPlayerEntity p) {
		stormTicks--;
		Vec3d mid = p.getPos();
		boolean hit = stormTicks % 10 == 0;
		onMobs(mc, p, p.getBoundingBox().expand(6.0, 3.0, 6.0), (sp, mob) -> {
			Vec3d to = mid.subtract(mob.getPos());
			double flat = Math.hypot(to.x, to.z);
			if (flat > 1.4) {
				mob.addVelocity(to.x / flat * 0.09, 0.01, to.z / flat * 0.09);
				mob.velocityModified = true;
			}
			if (hit && flat < 3.0) mob.damage(sp.getDamageSources().playerAttack(sp), 2f);
		});
	}

	/** Leaves a patch of your pixels on the ground. */
	private boolean dropMine(ClientPlayerEntity p) {
		if (!p.isOnGround()) {
			p.sendMessage(Text.literal("Stand on the ground to place a mine"), true);
			return false;
		}
		Mine mine = new Mine();
		mine.pos = p.getPos();
		for (int k = 0; k < mine.colors.length; k++) {
			int i = rng.nextInt(active);
			mine.colors[k] = new float[] {r[i], g[i], b[i]};
		}
		mines.add(mine);
		int maxMines = Math.max(1, Math.round(MAX_MINES * (1f - heartLoss)));
		while (mines.size() > maxMines) mines.remove(0);
		p.sendMessage(Text.literal("Pixel mine placed (" + mines.size() + "/" + maxMines + ") - it holds " + (int) (MINE_PIXELS * 100) + "% of your pixels from your feet"), true);
		return true;
	}

	/** A mine arms after a second, then explodes when a mob steps on it. */
	private void updateMines(MinecraftClient mc, ClientPlayerEntity p) {
		java.util.Iterator<Mine> it = mines.iterator();
		while (it.hasNext()) {
			Mine mine = it.next();
			if (++mine.age < 20) continue;
			Box trigger = new Box(mine.pos.x - 0.7, mine.pos.y - 0.2, mine.pos.z - 0.7,
				mine.pos.x + 0.7, mine.pos.y + 0.8, mine.pos.z + 0.7);
			if (mc.world.getEntitiesByClass(MobEntity.class, trigger, m -> m.isAlive() && !isPet(m, p)).isEmpty()) continue;
			for (float[] c : mine.colors) {
				for (int k = 0; k < 3; k++) {
					addDebris(mine.pos.x, mine.pos.y + 0.15, mine.pos.z, c[0], c[1], c[2], 0.55);
				}
			}
			blast(mc, p, mine.pos.add(0, 0.5, 0), 2.5, 10f, 0.8);
			it.remove();
		}
	}

	/** Reaches for the closest mob you can see. */
	private boolean grab(MinecraftClient mc, ClientPlayerEntity p) {
		MobEntity best = null;
		double bestDistance = GRAB_RANGE * GRAB_RANGE;
		for (MobEntity mob : mc.world.getEntitiesByClass(MobEntity.class, p.getBoundingBox().expand(GRAB_RANGE),
				m -> m.isAlive() && !isPet(m, p) && p.canSee(m))) {
			double d = mob.squaredDistanceTo(p);
			if (d < bestDistance) {
				bestDistance = d;
				best = mob;
			}
		}
		if (best == null) {
			p.sendMessage(Text.literal("No mob close enough to grab"), true);
			return false;
		}
		grabId = best.getId();
		grabTicks = GRAB_TICKS;
		p.sendMessage(Text.literal("Grabbed: ").append(best.getName()), true);
		return true;
	}

	/** The pixels reach out first, then drag the mob to you. */
	private void updateGrab(MinecraftClient mc, ClientPlayerEntity p) {
		grabTicks--;
		Entity target = mc.world.getEntityById(grabId);
		if (target == null || !target.isAlive()) {
			grabTicks = 0;
			return;
		}
		if (grabTicks > GRAB_TICKS - 8) return; // still reaching
		if (target.squaredDistanceTo(p) < 5.0 || grabTicks <= 8) {
			grabTicks = Math.min(grabTicks, 8); // the hand pulls back
			return;
		}
		MinecraftServer server = mc.getServer();
		if (server == null) return;
		final java.util.UUID id = p.getUuid();
		final int mobId = grabId;
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null || !(sp.getServerWorld().getEntityById(mobId) instanceof MobEntity mob)) return;
			Vec3d to = sp.getPos().subtract(mob.getPos());
			double len = to.length();
			if (len < 0.1) return;
			double speed = Math.min(0.7, len * 0.25);
			mob.setVelocity(to.x / len * speed, to.y / len * speed + 0.1, to.z / len * speed);
			mob.velocityModified = true;
			mob.fallDistance = 0f;
		});
	}

	/** Reshapes your pixels while a move is happening. */
	private void moveTargets(MinecraftClient mc, ClientPlayerEntity p, int n) {
		if (form == Form.HUMAN) return;
		double px = p.getX(), py = p.getY(), pz = p.getZ();

		if (squeezeOn) {
			// a flat, flowing stream of pixels along the ground
			double yaw = Math.toRadians(p.getYaw());
			double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -Math.cos(yaw), rz = -Math.sin(yaw);
			for (int i = 0; i < n; i++) {
				double along = (((i * 0.618034) % 1.0) - 0.5) * 1.1;
				double across = (((i * 0.754877) % 1.0) - 0.5) * 0.45;
				double flow = Math.sin(squeezeAge * 0.35 + i * 0.05) * 0.04;
				tx[i] = px + fx * along + rx * across;
				ty[i] = py + 0.05 + ((i * 0.381966) % 1.0) * 0.3 + flow;
				tz[i] = pz + fz * along + rz * across;
				tsz[i] = 0.85f;
			}
		}

		if (shieldOn) {
			// the wall's pixels stand in front of you; the rest stay as your body
			double yaw = Math.toRadians(p.getYaw());
			double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -Math.cos(yaw), rz = -Math.sin(yaw);
			double grow = Math.min(1.0, shieldAge / 6.0);
			double dist = 0.5 + 1.1 * grow;
			for (int i = 0; i < n; i++) {
				if (i % 20 >= shieldSlots) continue;
				double u = (((i * 0.618034) % 1.0) - 0.5) * 2.8 * grow;
				double v = ((i * 0.754877) % 1.0) * 2.5 * grow;
				double ripple = Math.sin(shieldAge * 0.25 + i * 0.37) * 0.04;
				tx[i] = px + fx * (dist + ripple) + rx * u;
				ty[i] = py + 0.05 + v;
				tz[i] = pz + fz * (dist + ripple) + rz * u;
				tsz[i] = 1.05f;
			}
		}

		if (stormTicks > 0) {
			double spin = (STORM_TICKS - stormTicks) * 0.55;
			for (int i = 0; i < n; i++) {
				double high = (i * 0.618034) % 1.0;
				double loose = (i * 0.754877) % 1.0;
				double ang = i * 2.399963 + spin * (1.4 - high * 0.5);
				double rad = 0.5 + high * 2.2 + loose * 0.35;
				tx[i] = px + Math.cos(ang) * rad;
				ty[i] = py + 0.1 + high * 2.8;
				tz[i] = pz + Math.sin(ang) * rad;
				tsz[i] = 1f;
			}
		}

		if (burstTicks > 0) {
			double t = 1.0 - burstTicks / (double) BURST_TICKS;
			double out = Math.sin(Math.PI * Math.min(1.0, t * 1.15)) * 3.5;
			for (int i = 0; i < n; i++) {
				double high = 1.0 - 2.0 * ((i + 0.5) / n); // spreads the pixels evenly over a ball
				double flat = Math.sqrt(1.0 - high * high);
				double ang = i * 2.399963;
				double reach = out * (0.65 + 0.35 * ((i * 0.618034) % 1.0));
				tx[i] += Math.cos(ang) * flat * reach;
				ty[i] += Math.max(-0.6, high * reach * 0.7);
				tz[i] += Math.sin(ang) * flat * reach;
			}
		}

		if (spearTicks > 0 && spearStart != null) {
			// shoots out quickly, holds, then comes home
			double t = 1.0 - spearTicks / (double) SPEAR_TICKS;
			double reach = t < 0.25 ? t / 0.25 : t < 0.6 ? 1.0 : (1.0 - t) / 0.4;
			line(n, 3, spearStart, spearEnd, reach, 0.16);
		}

		if (grabTicks > 0) {
			Entity target = mc.world.getEntityById(grabId);
			if (target != null) {
				HandPose hand = handPose(p, target, 1f, false);
				line(n, 4, new Vec3d(px, py + 1.0, pz), hand.wrist, 1.0, 0.12);
			}
		}
	}

	/** Sends every nth pixel out along a line. */
	private void line(int n, int every, Vec3d from, Vec3d to, double reach, double thickness) {
		for (int i = 0; i < n; i += every) {
			double along = ((i * 0.754877) % 1.0) * reach;
			double ang = i * 2.399963;
			double rad = thickness * Math.sqrt((i * 0.618034) % 1.0) * (1.0 - along * 0.5);
			tx[i] = from.x + (to.x - from.x) * along + Math.cos(ang) * rad;
			ty[i] = from.y + (to.y - from.y) * along + Math.sin(ang * 1.7) * rad;
			tz[i] = from.z + (to.z - from.z) * along + Math.sin(ang) * rad;
			tsz[i] = 1.1f;
		}
	}

	/** Draws the mines and the loose pixels from explosions. */
	private void drawMoves(MatrixStack matrices, Vec3d cam) {
		if (mines.isEmpty() && debris.isEmpty() && suck.isEmpty()) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);
		for (Mine mine : mines) {
			// armed mines glow on and off
			float glow = mine.age >= 20 && mine.age % 20 < 5 ? 1.5f : 1f;
			for (int k = 0; k < mine.colors.length; k++) {
				double ang = k * 2.399963, rad = 0.55 * Math.sqrt((k + 0.5) / mine.colors.length);
				float[] c = mine.colors[k];
				cube(buf, m, (float) (mine.pos.x + Math.cos(ang) * rad - cam.x), (float) (mine.pos.y + 0.04 - cam.y),
					(float) (mine.pos.z + Math.sin(ang) * rad - cam.z), 0.04f,
					Math.min(1f, c[0] * light * glow), Math.min(1f, c[1] * light * glow), Math.min(1f, c[2] * light * glow));
			}
		}
		for (double[] d : debris) {
			float h = 0.035f * (float) Math.min(1.0, d[9] / 10.0);
			cube(buf, m, (float) (d[0] - cam.x), (float) (d[1] - cam.y), (float) (d[2] - cam.z), h,
				(float) d[6] * light, (float) d[7] * light, (float) d[8] * light);
		}
		for (double[] f : suck) {
			cube(buf, m, (float) (f[0] - cam.x), (float) (f[1] - cam.y), (float) (f[2] - cam.z), 0.045f,
				Math.min(1f, (float) f[6] * light * 1.2f), Math.min(1f, (float) f[7] * light * 1.2f), Math.min(1f, (float) f[8] * light * 1.2f));
		}
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	// ------------------------------------------------- first-person moves and the big hand

	/** Where the giant grabbing hand is, which way it points, how big it is and how closed it is. */
	private static final class HandPose {
		Vec3d start, wrist, ahead, side, up;
		double unit, curl;
	}

	private HandPose handPose(ClientPlayerEntity p, Entity target, float delta, boolean firstPerson) {
		HandPose hand = new HandPose();
		double elapsed = GRAB_TICKS - grabTicks + delta;
		// reaches out, stays, then pulls back during the last 8 ticks
		double reach = MathHelper.clamp(Math.min(elapsed / 8.0, (grabTicks + 1.0 - delta) / 8.0), 0.0, 1.0);
		reach = reach * reach * (3.0 - 2.0 * reach);
		hand.curl = MathHelper.clamp((elapsed - 6.0) / 4.0, 0.0, 1.0);

		Vec3d feet = p.getLerpedPos(delta);
		Vec3d eye = p.getCameraPosVec(delta);
		double yaw = Math.toRadians(p.getYaw(delta));
		Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
		hand.start = firstPerson
			? eye.add(p.getRotationVec(delta).multiply(0.5)).add(right.multiply(0.45)).add(0, -0.45, 0)
			: feet.add(right.multiply(0.35)).add(0, 1.2, 0);

		double size = MathHelper.clamp((double) Math.max(target.getWidth(), target.getHeight()), 0.8, 2.4);
		hand.unit = size / 12.0 * (0.35 + 0.65 * reach);
		Vec3d middle = target.getLerpedPos(delta).add(0, target.getHeight() * 0.5, 0);
		Vec3d to = middle.subtract(hand.start);
		hand.ahead = to.lengthSquared() < 0.01 ? p.getRotationVec(delta) : to.normalize();
		Vec3d side = hand.ahead.crossProduct(new Vec3d(0, 1, 0));
		hand.side = side.lengthSquared() < 0.001 ? right : side.normalize();
		hand.up = hand.side.crossProduct(hand.ahead).normalize();
		// the palm sits just above and in front of the mob, so the fingers close around it
		Vec3d goal = middle.subtract(hand.ahead.multiply(size * 0.55)).add(hand.up.multiply(size * 0.35));
		hand.wrist = hand.start.add(goal.subtract(hand.start).multiply(reach));
		return hand;
	}

	/** One cube of the hand. u is sideways, v up, w forwards, measured in hand pixels. */
	private void handCube(BufferBuilder buf, Matrix4f m, Vec3d cam, HandPose hand, double u, double v, double w,
			java.util.List<Integer> skin, int seed) {
		Vec3d at = hand.wrist.add(hand.side.multiply(u * hand.unit)).add(hand.up.multiply(v * hand.unit))
			.add(hand.ahead.multiply(w * hand.unit));
		int k = skin.get(Math.floorMod(seed * 31, skin.size()));
		cube(buf, m, (float) (at.x - cam.x), (float) (at.y - cam.y), (float) (at.z - cam.z), (float) (hand.unit * 0.55),
			wornR[k] * light, wornG[k] * light, wornB[k] * light);
	}

	private void drawBigHand(BufferBuilder buf, Matrix4f m, Vec3d cam, HandPose hand) {
		java.util.List<Integer> skin = new java.util.ArrayList<>();
		for (int i = 0; i < body.count; i++) if (body.part[i] == Template.R_ARM) skin.add(i);
		if (skin.isEmpty()) return;
		int seed = 0;
		// palm
		for (int u = -4; u <= 3; u++) {
			for (int w = 0; w <= 5; w++) {
				handCube(buf, m, cam, hand, u + 0.5, -0.5, w, skin, seed++);
				handCube(buf, m, cam, hand, u + 0.5, 0.5, w, skin, seed++);
			}
		}
		// four fingers that bend downwards as the hand closes
		double[] length = {5.5, 7.0, 7.5, 6.0};
		for (int f = 0; f < 4; f++) {
			double v = 0, w = 5.5;
			for (double d = 0; d <= length[f]; d += 0.7) {
				double bend = 0.2 + hand.curl * 2.2 * d / length[f];
				v -= Math.sin(bend) * 0.7;
				w += Math.cos(bend) * 0.7;
				for (int k = 0; k < 4; k++) {
					handCube(buf, m, cam, hand, -3.3 + f * 2.2 + (k % 2 - 0.5) * 0.8, v + (k / 2 - 0.5) * 0.8, w, skin, seed++);
				}
			}
		}
		// thumb, on the inner side
		double u = -4.0, v = 0, w = 1.5;
		for (double d = 0; d <= 5.0; d += 0.7) {
			double bend = hand.curl * 1.8 * d / 5.0;
			u -= (0.45 - hand.curl * 0.35);
			v -= Math.sin(bend) * 0.7;
			w += Math.cos(bend) * 0.5;
			for (int k = 0; k < 4; k++) {
				handCube(buf, m, cam, hand, u + (k % 2 - 0.5) * 0.9, v + (k / 2 - 0.5) * 0.9, w, skin, seed++);
			}
		}
		// the arm stretching back to you
		Vec3d arm = hand.wrist.subtract(hand.start);
		int steps = (int) Math.min(70, arm.length() / (hand.unit * 0.9));
		for (int i = 0; i < steps; i++) {
			Vec3d at = hand.start.add(arm.multiply((double) i / steps));
			double thick = 0.45 + 0.55 * i / steps;
			for (int k = 0; k < 4; k++) {
				Vec3d c = at.add(hand.side.multiply((k % 2 - 0.5) * 2.0 * hand.unit * thick))
					.add(hand.up.multiply((k / 2 - 0.5) * 1.2 * hand.unit * thick));
				int sk = skin.get(Math.floorMod(seed++ * 31, skin.size()));
				cube(buf, m, (float) (c.x - cam.x), (float) (c.y - cam.y), (float) (c.z - cam.z),
					(float) (hand.unit * thick * 0.7), wornR[sk] * light, wornG[sk] * light, wornB[sk] * light);
			}
		}
	}

	/** One loose pixel in your own colours, for the first-person views. */
	private void viewCube(BufferBuilder buf, Matrix4f m, Vec3d cam, double x0, double y0, double z0, float h, int k) {
		int i = Math.floorMod(k * 37, active);
		cube(buf, m, (float) (x0 - cam.x), (float) (y0 - cam.y), (float) (z0 - cam.z), h,
			r[i] * light, g[i] * light, b[i] * light);
	}

	private void updateFlyView(ClientPlayerEntity p) {
		boolean flying = form == Form.SWARM && p.getAbilities().flying && !p.isSpectator();
		flyView = MathHelper.clamp(flyView + (flying ? 0.12f : -0.15f), 0f, 1f);
		double dx = p.getX() - p.prevX, dy = p.getY() - p.prevY, dz = p.getZ() - p.prevZ;
		double speed = Math.sqrt(dx * dx + dy * dy + dz * dz);
		// eases between hovering (0) and full flight (1)
		flyMoving += (MathHelper.clamp((speed - 0.05) / 0.4, 0.0, 1.0) - flyMoving) * 0.2;
		flyRate = 0.1 + Math.min(speed, 1.5) * 0.9;
		flyPhase += flyRate;
	}

	/** Flying through your own eyes. The middle of the screen is left clear so you can see where you go. */
	private void drawFlyView(BufferBuilder buf, Matrix4f m, Vec3d cam, ClientPlayerEntity p, float delta) {
		Vec3d eye = p.getCameraPosVec(delta);
		Vec3d look = p.getRotationVec(delta);
		double yaw = Math.toRadians(p.getYaw(delta));
		Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
		Vec3d top = right.crossProduct(look).normalize();
		double time = p.age + delta;
		double phase = flyPhase + flyRate * delta;
		// fewer pixels when flying has used most of them up
		float amount = flyView * (1f - flightLoss * 0.7f);

		Vec3d move = new Vec3d(p.getX() - p.prevX, p.getY() - p.prevY, p.getZ() - p.prevZ);
		Vec3d dir = move.lengthSquared() > 0.001 ? move.normalize() : look;
		Vec3d side = dir.crossProduct(new Vec3d(0, 1, 0));
		side = side.lengthSquared() < 0.001 ? right : side.normalize();
		Vec3d over = side.crossProduct(dir);

		// streaks of pixels rushing past
		int streaks = (int) (110 * amount * flyMoving);
		for (int k = 0; k < streaks; k++) {
			double along = 7.0 - ((phase + ((k * 0.754877) % 1.0) * 8.0) % 8.0);
			double ang = k * 2.399963;
			double rad = 1.0 + ((k * 0.618034) % 1.0) * 1.6;
			Vec3d at = eye.add(side.multiply(Math.cos(ang) * rad)).add(over.multiply(Math.sin(ang) * rad));
			for (int tail = 0; tail < 4; tail++) {
				double a = along + tail * (0.08 + 0.18 * flyMoving);
				viewCube(buf, m, cam, at.x + dir.x * a, at.y + dir.y * a, at.z + dir.z * a,
					0.022f * (1f - tail * 0.2f), k);
			}
		}

		// pixels peeling off your two hands, in the bottom corners of the screen
		for (int hand = -1; hand <= 1; hand += 2) {
			Vec3d base = eye.add(look.multiply(0.8)).add(right.multiply(hand * 0.62)).add(top.multiply(-0.42));
			int count = (int) (45 * amount);
			for (int k = 0; k < count; k++) {
				double life = (time * (0.04 + 0.05 * flyMoving) + k * 0.618034) % 1.0; // 0 new, 1 gone
				double ang = k * 2.399963 + time * 0.2 * hand;
				double spread = 0.03 + life * 0.16;
				Vec3d at = base.add(look.multiply(-life * 0.45 * flyMoving))
					.add(right.multiply(hand * life * 0.22 + Math.cos(ang) * spread))
					.add(top.multiply(Math.sin(ang) * spread - life * 0.1 * (1.0 - flyMoving)));
				viewCube(buf, m, cam, at.x, at.y, at.z, (float) (0.016 * (1.0 - life)), k + hand * 500);
			}
		}

		// hovering: a slow ring turns around you, seen when you look down or around
		int ring = (int) (150 * amount * (1.0 - flyMoving));
		Vec3d feet = p.getLerpedPos(delta);
		for (int k = 0; k < ring; k++) {
			double ang = k * 2.399963 + time * 0.12;
			double rad = 0.8 + ((k * 0.618034) % 1.0) * 0.9;
			double y0 = feet.y + 0.2 + Math.sin(ang * 2.0 + time * 0.1) * 0.12 + ((k * 0.754877) % 1.0) * 0.45;
			viewCube(buf, m, cam, feet.x + Math.cos(ang) * rad, y0, feet.z + Math.sin(ang) * rad, 0.03f, k);
		}
	}

	/** The big hand (both views), and what the burst, spear and storm look like through your own eyes. */
	private void drawMoveViews(MinecraftClient mc, MatrixStack matrices, Vec3d cam, boolean firstPerson) {
		ClientPlayerEntity p = mc.player;
		if (p == null || body == null || active == 0 || form == Form.HUMAN) return;
		boolean own = firstPerson && (burstTicks > 0 || spearTicks > 0 || stormTicks > 0 || flyView > 0.02f);
		Entity target = grabTicks > 0 ? mc.world.getEntityById(grabId) : null;
		if (!own && target == null) return;

		float delta = mc.getRenderTickCounter().getTickDelta(false);
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);

		if (target != null) drawBigHand(buf, m, cam, handPose(p, target, delta, firstPerson));

		Vec3d feet = p.getLerpedPos(delta);
		if (firstPerson && flyView > 0.02f) drawFlyView(buf, m, cam, p, delta);

		if (firstPerson && burstTicks > 0) {
			// a shell of pixels rushing away from you
			double t = MathHelper.clamp((BURST_TICKS - burstTicks + delta) / (double) BURST_TICKS, 0.0, 1.0);
			double out = 1.0 - (1.0 - t) * (1.0 - t);
			float h = (float) (0.05 * (1.0 - t));
			for (int k = 0; k < 420; k++) {
				double high = 1.0 - 2.0 * ((k + 0.5) / 420);
				double flat = Math.sqrt(1.0 - high * high);
				double ang = k * 2.399963;
				double reach = 0.9 + out * 3.8 * (0.7 + 0.3 * ((k * 0.618034) % 1.0));
				viewCube(buf, m, cam, feet.x + Math.cos(ang) * flat * reach, feet.y + 1.1 + high * reach * 0.6,
					feet.z + Math.sin(ang) * flat * reach, h, k);
			}
		}

		if (firstPerson && spearTicks > 0 && spearStart != null) {
			// thrown from your hand, with a pointed tip
			double t = MathHelper.clamp((SPEAR_TICKS - spearTicks + delta) / (double) SPEAR_TICKS, 0.0, 1.0);
			double reach = t < 0.25 ? t / 0.25 : t < 0.6 ? 1.0 : (1.0 - t) / 0.4;
			double yaw = Math.toRadians(p.getYaw(delta));
			Vec3d from = p.getCameraPosVec(delta).add(p.getRotationVec(delta).multiply(0.6))
				.add(-Math.cos(yaw) * 0.35, -0.3, -Math.sin(yaw) * 0.35);
			Vec3d line = spearEnd.subtract(from);
			double length = Math.max(0.1, line.length());
			for (int k = 0; k < 360; k++) {
				double along = ((k * 0.754877) % 1.0) * reach;
				double fromTip = (reach - along) * length;
				double wide = fromTip < 0.7 ? 0.22 * fromTip / 0.7 : 0.06;
				double ang = k * 2.399963 + along * 14.0 - t * 12.0;
				Vec3d at = from.add(line.multiply(along));
				viewCube(buf, m, cam, at.x + Math.cos(ang) * wide, at.y + Math.sin(ang) * wide,
					at.z + Math.cos(ang * 1.3) * wide, 0.028f, k);
			}
		}

		if (firstPerson && stormTicks > 0) {
			// the whirlwind spins around you, far enough out that you can still see
			double time = STORM_TICKS - stormTicks + delta;
			float fade = (float) MathHelper.clamp(Math.min(time / 8.0, stormTicks / 8.0), 0.0, 1.0);
			for (int k = 0; k < 420; k++) {
				double high = (k * 0.618034) % 1.0;
				double ang = k * 2.399963 + time * 0.55 * (1.4 - high * 0.5);
				double rad = 1.3 + high * 2.0 + ((k * 0.754877) % 1.0) * 0.5;
				viewCube(buf, m, cam, feet.x + Math.cos(ang) * rad, feet.y + 0.1 + high * 3.0,
					feet.z + Math.sin(ang) * rad, 0.04f * fade, k);
			}
		}

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	// ------------------------------------------------------------------ tick

	/** In survival, flying uses up your pixels. They come back when you stop, and you cannot fly with none left. */
	private void updateFlightLoss(MinecraftClient mc, ClientPlayerEntity p) {
		long now = mc.world.getTime();
		int dt = lossStamp < 0 ? 1 : (int) Math.max(1, Math.min(now - lossStamp, 2000));
		lossStamp = now;
		if (p.isCreative() || p.isSpectator()) {
			flightLoss = 0f;
			flightExhausted = false;
			return;
		}
		if (form == Form.SWARM && p.getAbilities().flying) {
			flightLoss = Math.min(1f, flightLoss + dt / (float) FLIGHT_TICKS);
			if (outRaw() >= 1f && !flightExhausted) {
				flightExhausted = true;
				p.sendMessage(Text.literal("Out of pixels - they are coming back"), true);
			}
		} else {
			flightLoss = Math.max(0f, flightLoss - dt / (float) REGEN_TICKS);
			if (flightLoss <= 0f && outRaw() < 0.95f) flightExhausted = false;
		}
	}

	/** While you fly in survival your pixels are left behind in the air. When you stop, they fly back to you. */
	private void updateFlightTrail(ClientPlayerEntity p) {
		boolean flying = form == Form.SWARM && p.getAbilities().flying && !p.isCreative() && !p.isSpectator() && active > 0;
		if (flying) {
			for (int k = 0; k < 8; k++) {
				int i = rng.nextInt(active);
				flightTrail.add(new double[] {x[i], y[i], z[i], r[i], g[i], b[i], 0, rng.nextInt(80)});
			}
			while (flightTrail.size() > MAX_FLIGHT_TRAIL) flightTrail.removeFirst();
		}
		double cx = p.getX(), cy = p.getY() + 0.9, cz = p.getZ();
		java.util.Iterator<double[]> it = flightTrail.iterator();
		while (it.hasNext()) {
			double[] t = it.next();
			t[6]++;
			if (t[6] > 600) {
				it.remove();
				continue;
			}
			if (flying) continue;
			if (t[7] > 0) { // each pixel waits a little, so they come back one after another
				t[7]--;
				continue;
			}
			t[0] += (cx - t[0]) * 0.15;
			t[1] += (cy - t[1]) * 0.15;
			t[2] += (cz - t[2]) * 0.15;
			double dx = cx - t[0], dy = cy - t[1], dz = cz - t[2];
			if (dx * dx + dy * dy + dz * dz < 0.25) it.remove();
		}
	}

	private void drawFlightTrail(MatrixStack matrices, Vec3d cam) {
		if (flightTrail.isEmpty()) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);
		for (double[] t : flightTrail) {
			cube(buf, m, (float) (t[0] - cam.x), (float) (t[1] - cam.y), (float) (t[2] - cam.z), 0.045f,
				(float) t[3] * light, (float) t[4] * light, (float) t[5] * light);
		}
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	/** True while this particle has been used up by flying. */
	private boolean isLost(int i) {
		if (lostRandom > 0f && ((i * 61) % 100) < lostRandom * 100f) return true;
		if (lostFeet > 0f && i < lostFeet * Math.max(1, active)) return true; // the lowest pixels are your feet
		if (lostArms > 0f && body != null && bodyOrder != null && i < bodyOrder.length) {
			int part = body.part[bodyOrder[i]];
			if ((part == Template.R_ARM || part == Template.L_ARM) && ((i * 61) % 100) < lostArms * 100f) return true;
		}
		return false;
	}

	public void tick(MinecraftClient mc, ClientPlayerEntity p) {
		updateFlightLoss(mc, p);
		updateFlightTrail(p);
		updateFlight(mc, p);
		updateTrails(mc, p);
		updateMoves(mc, p);
		if (form == Form.HUMAN && (returning <= 0 || --returning <= 0)) {
			eff = Form.HUMAN;
			updateHitbox(mc, p, false);
			calmPlayer = null;
			if (sizeStage != 0) setSize(mc, p, 0);
			anchorKey(mc, p); // the block you left behind stays until you press J
			clear();
			return;
		}

		// Crouching in Swarm form turns you into a block (held block, tree above you, or the ground under you).
		boolean blockMode = form == Form.SWARM && p.isSneaking()
			&& !p.getAbilities().flying && !p.isTouchingWater() && !p.isFallFlying();
		eff = blockMode ? Form.DISGUISE : form;
		if (eff == Form.DISGUISE) {
			crouchTicks++;
		} else {
			crouchTicks = 0;
			disguise = null;
			cell = null;
			settle = 0;
		}
		updateHitbox(mc, p, eff == Form.DISGUISE || eff == Form.CUBE);

		updateBody(p);
		if (body == null) {
			haveForm = false;
			return;
		}

		double px = p.getX(), py = p.getY(), pz = p.getZ();
		int n = Math.min(body.count, MAX);
		dressUp(mc, p);

		updateBoat(mc, p);
		boolean boat = boatTicks > 0;

		if (eff == Form.DISGUISE) {
			updateDisguise(mc, p);
		}
		anchorKey(mc, p);
		dashKey(mc, p);
		copyKey(mc, p);
		possessKey(mc, p);
		babyKey(mc, p);
		mobActionKey(mc, p);
		mobPower(mc, p);
		calmMobs(mc, p);
		reactions(mc, p);
		bridgeKey(mc, p);
		sizeKey(mc, p);
		if (sizeStage != 0 && (mimicActive || eff != Form.SWARM)) setSize(mc, p, 0);
		boolean possessing = mimicActive;
		boolean disguised = eff == Form.DISGUISE && block != null && disguise != null;

		if (disguised) {
			BlockPos now = BlockPos.ofFloored(px, py + 0.5, pz);
			if (!now.equals(cell)) {
				cell = now;
				settle = 0;
			} else if (settle < SETTLE_TICKS) {
				settle++;
			}
			for (int i = 0; i < n; i++) {
				int j = blockOrder[(int) ((long) i * block.count / n)];
				tx[i] = cell.getX() + 0.5 + block.x[j] / 16.0;
				ty[i] = cell.getY() + 0.5 + block.y[j] / 16.0;
				tz[i] = cell.getZ() + 0.5 + block.z[j] / 16.0;
				tsz[i] = 1.05f;
			}
		} else if (eff == Form.CUBE || eff == Form.DISGUISE) {
			for (int i = 0; i < n; i++) {
				float[] c = cubePoints[(int) ((long) i * CUBE_POINTS / n)];
				tx[i] = px + c[0] / 16.0;
				ty[i] = py + 0.5 + c[1] / 16.0;
				tz[i] = pz + c[2] / 16.0;
				tsz[i] = 1f;
			}
		} else if (eff == Form.SWARM && p.getAbilities().flying) {
			age++;
			flightTargets(p, n, hasLast ? px - lastX : 0, hasLast ? py - lastY : 0, hasLast ? pz - lastZ : 0);
		} else if (boat) {
			boatTargets(p, n, hasLast ? Math.hypot(px - lastX, pz - lastZ) : 0);
		} else {
			bodyTargets(body, p, n);
			for (int i = 0; i < n; i++) tsz[i] = body.size[bodyOrder[i]] * 0.95f * p.getScale();
		}

		// falling in Swarm form: your pixels trail behind, the higher ones the most
		boolean falling = eff == Form.SWARM && !boat && !p.isOnGround() && !p.getAbilities().flying
			&& !p.isFallFlying() && !p.isTouchingWater() && hasLast;
		if (falling) {
			float want = (float) MathHelper.clamp((lastY - py - 0.4) * 2.5, 0.0, 1.0);
			fallStretch += (want - fallStretch) * 0.25f;
		} else {
			fallStretch = 0f;
		}
		if (fallStretch > 0.01f) {
			for (int i = 0; i < n; i++) {
				double high = MathHelper.clamp((ty[i] - py) / 2.0, 0.0, 1.1);
				double loose = (i * 0.618034) % 1.0;
				ty[i] += fallStretch * high * (1.5 + loose * loose * 0.8);
				tx[i] += fallStretch * Math.cos(i * 2.399963) * loose * 0.12;
				tz[i] += fallStretch * Math.sin(i * 2.399963) * loose * 0.12;
			}
		}

		// after a hard landing, your head drops while the rest splashes into a ring, then you rebuild
		if (slamTimer > 0 && eff == Form.SWARM) {
			float prog = 1f - slamTimer / (float) SLAM_TICKS;
			float spread = prog < 0.15f ? prog / 0.15f : prog > 0.55f ? (1f - prog) / 0.45f : 1f;
			spread = spread * spread * (3f - 2f * spread);
			for (int i = 0; i < n; i++) {
				double high = ty[i] - py;
				if (high >= 1.45) {
					ty[i] -= spread * 1.1;
					continue;
				}
				double ang = i * 2.399963;
				double s = (i * 0.754877) % 1.0;
				boolean wide = high < 0.75 || i % 3 == 0;
				double rad = wide ? 0.4 + 1.6 * Math.sqrt(s) : 0.6 * Math.sqrt(s);
				double low = wide ? 0.03 + ((i * 0.618034) % 1.0) * 0.12 : 0.1 + 0.45 * (1.0 - rad / 0.6);
				tx[i] = MathHelper.lerp((double) spread, tx[i], px + Math.cos(ang) * rad);
				tz[i] = MathHelper.lerp((double) spread, tz[i], pz + Math.sin(ang) * rad);
				ty[i] = MathHelper.lerp((double) spread, ty[i], py + low);
			}
		}

		// leaving human form: a soft ripple runs up your body
		if (appearing > 0 && form != Form.HUMAN) {
			float t = 1f - appearing / (float) APPEAR_TICKS;
			// at the start, pixels are a little bigger so they cover the whole body without gaps
			float solidness = MathHelper.clamp((0.3f - t) / 0.3f, 0f, 1f);
			for (int i = 0; i < n; i++) {
				double high = MathHelper.clamp((ty[i] - py) / 2.0, 0.0, 1.0);
				double local = MathHelper.clamp(t * 1.7 - high * 0.7, 0.0, 1.0);
				double wave = Math.sin(Math.PI * local);
				wave *= wave; // eases in and out
				double dirX = tx[i] - px, dirZ = tz[i] - pz;
				double ang = Math.atan2(dirZ, dirX) + wave * 0.9; // a slight twirl
				double rad = Math.sqrt(dirX * dirX + dirZ * dirZ) + wave * (0.16 + ((i * 0.618034) % 1.0) * 0.1);
				tx[i] = px + Math.cos(ang) * rad;
				tz[i] = pz + Math.sin(ang) * rad;
				ty[i] += wave * 0.08;
				tsz[i] = (float) MathHelper.lerp((double) solidness, tsz[i] * (1.0 - 0.25 * wave), 1.15);
			}
			appearing--;
		}

		// back to human: the pixels swirl out, wind back in, then peel off your body and fade away
		if (form == Form.HUMAN) {
			float t = 1f - returning / (float) RETURN_TICKS;
			float reveal = 1f - REVEAL_TICKS / (float) RETURN_TICKS;
			double fade = MathHelper.clamp((t - reveal) / (0.92 - reveal), 0.0, 1.0);
			for (int i = 0; i < n; i++) {
				double high = MathHelper.clamp((ty[i] - py) / 2.0, 0.0, 1.0);
				double loose = (i * 0.618034) % 1.0;
				double local = MathHelper.clamp(t / 0.75 * 1.3 - (1.0 - high) * 0.3, 0.0, 1.0); // head first
				double swirl = Math.sin(Math.PI * local);
				double dirX = tx[i] - px, dirZ = tz[i] - pz;
				double ang = Math.atan2(dirZ, dirX) + swirl * 2.4 + fade * 0.8;
				double rad = Math.sqrt(dirX * dirX + dirZ * dirZ)
					+ swirl * (0.35 + loose * 0.35) + fade * (0.12 + loose * 0.35);
				tx[i] = px + Math.cos(ang) * rad;
				tz[i] = pz + Math.sin(ang) * rad;
				ty[i] += swirl * (loose - 0.4) * 0.3 + fade * loose * 0.45;
				tsz[i] = (float) ((tsz[i] * (1.0 - 0.2 * swirl)) * (1.0 - fade));
			}
		}

		// turning into a mob: the pixels wrap around it, then take its shape where you stand
		if (possessing) mimicTargets(mc, p, n);

		moveTargets(mc, p, n);
		if (stormTicks > 0 || burstTicks > 0 || spearTicks > 0 || grabTicks > 0) settle = 0;

		// crouch in Block form (G) to melt into a puddle; let go to rebuild. Swarm form never melts.
		boolean blockForm = eff == Form.CUBE;
		if (blockForm && p.isSneaking() && p.isOnGround()) melt = Math.min(1f, melt + 0.04f);
		else melt = Math.max(0f, melt - 0.08f);
		if (blockForm && melt > 0f && !possessing) {
			if (disguised) settle = 0;
			meltTargets(p, n, disguised);
		}

		// new particles start exactly on your body
		if (active < n) {
			double[] sx = tx.clone(), sy = ty.clone(), sz2 = tz.clone();
			bodyTargets(body, p, n);
			for (int i = active; i < n; i++) {
				int k = bodyOrder[i];
				x[i] = ox[i] = tx[i];
				y[i] = oy[i] = ty[i];
				z[i] = oz[i] = tz[i];
				vx[i] = (rng.nextFloat() - .5f) * .08f;
				vy[i] = (rng.nextFloat() - .5f) * .08f;
				vz[i] = (rng.nextFloat() - .5f) * .08f;
				r[i] = wornR[k];
				g[i] = wornG[k];
				b[i] = wornB[k];
				sz[i] = body.size[k] * 0.95f;
			}
			System.arraycopy(sx, 0, tx, 0, n);
			System.arraycopy(sy, 0, ty, 0, n);
			System.arraycopy(sz2, 0, tz, 0, n);
		}
		active = n;
		haveForm = true;

		// carry particles along with you, except when they are locked to the block grid
		double dx = 0, dy = 0, dz = 0;
		if (hasLast && !disguised) {
			dx = px - lastX;
			dy = py - lastY;
			dz = pz - lastZ;
		}
		double fall = hasLast ? py - lastY : 0;
		boolean onGround = p.isOnGround();
		if (!onGround) {
			airMin = Math.min(airMin, (float) fall);
			if (wasGround) airTop = hasLast ? lastY : py;
			airTop = Math.max(airTop, py);
			// water, flying and gliding take the fall away, so they start the count again
			if (p.isTouchingWater() || p.getAbilities().flying || p.isFallFlying()) airTop = py;
		} else {
			if (!wasGround && airTop - py > SLAM_MIN_DROP && eff == Form.SWARM && !boat) slam(n, -airMin, py);
			airMin = 0f;
			airTop = py;
		}
		wasGround = onGround;
		// how long you have stood still
		double moved = hasLast ? Math.abs(px - lastX) + Math.abs(py - lastY) + Math.abs(pz - lastZ) : 1.0;
		if (moved < 0.01) stillTicks++;
		else stillTicks = 0;
		lastX = px; lastY = py; lastZ = pz; hasLast = true;

		// standing still for a while, your pixels float and shimmer gently
		idleAge++;
		float idleWant = stillTicks > 100 && eff == Form.SWARM && !boat && !possessing && !p.getAbilities().flying ? 1f : 0f;
		idle += (idleWant - idle) * 0.03f;
		if (idle > 0.01f) {
			for (int i = 0; i < n; i++) {
				tx[i] += idle * 0.025 * Math.sin(idleAge * 0.07 + i * 1.3);
				ty[i] += idle * 0.035 * Math.sin(idleAge * 0.06 + i * 0.7);
				tz[i] += idle * 0.025 * Math.cos(idleAge * 0.05 + i * 1.1);
			}
		}

		if (slamTimer > 0) slamTimer--;
		float stiff = slamTimer > 0 ? STIFF * 0.7f : STIFF;
		float jitter = appearing > 0 || form == Form.HUMAN ? 0f : boat ? 0.003f : eff == Form.SWARM ? 0.014f : eff == Form.CUBE ? 0.006f : 0f;

		boolean posed = acting && eff == Form.SWARM && !boat && !p.getAbilities().flying;
		for (int i = 0; i < n; i++) {
			ox[i] = x[i]; oy[i] = y[i]; oz[i] = z[i];
			x[i] += dx; y[i] += dy; z[i] += dz;
			int limb = posed ? body.part[bodyOrder[i]] : -1;
			boolean quick = limb == Template.R_ARM || limb == Template.L_ARM; // fast arm movement
			float keep = quick ? 0.15f : DAMP, pull = quick ? 0.75f : stiff;
			if (dyingNow) {
				keep = 0.9f; // no longer held together
				pull = 0f;
			}
			vx[i] = vx[i] * keep + (float) (tx[i] - x[i]) * pull + (rng.nextFloat() - .5f) * jitter;
			vy[i] = vy[i] * keep + (float) (ty[i] - y[i]) * pull + (rng.nextFloat() - .5f) * jitter;
			vz[i] = vz[i] * keep + (float) (tz[i] - z[i]) * pull + (rng.nextFloat() - .5f) * jitter;
			if (dyingNow) vy[i] -= 0.03f;
			else if (burningNow) vy[i] += 0.006f * rng.nextFloat(); // embers drift up
			x[i] += vx[i]; y[i] += vy[i]; z[i] += vz[i];
			if (dyingNow && y[i] < deathY + 0.03) { // the pile on the ground
				y[i] = deathY + 0.03;
				vy[i] = 0f;
				vx[i] *= 0.5f;
				vz[i] *= 0.5f;
			}

			// colour: your skin, except a disguise takes the block's colours
			float cr, cg, cb;
			if (possessing) {
				cr = mimicR[i]; cg = mimicG[i]; cb = mimicB[i];
			} else if (disguised) {
				int j = blockOrder[(int) ((long) i * block.count / n)];
				cr = block.r[j]; cg = block.g[j]; cb = block.b[j];
			} else if (boat) {
				float[] q = boatPoints[(int) ((long) i * boatPoints.length / n)];
				cr = q[3]; cg = q[4]; cb = q[5];
			} else {
				int rank = i;
				if (eff == Form.CUBE && !possessing) {
					// particles sharing a cube point share a colour, which stops flickering
					int point = (int) ((long) i * CUBE_POINTS / n);
					rank = (int) ((long) point * n / CUBE_POINTS);
				}
				int k = bodyOrder[rank];
				cr = wornR[k]; cg = wornG[k]; cb = wornB[k];
			}
			if (shieldOn && i % 20 < shieldSlots) { // the wall glows blue
				cr = cr * 0.5f + 0.1f;
				cg = cg * 0.5f + 0.4f;
				cb = cb * 0.5f + 0.5f;
			}
			glowing[i] = possessing && glowPixel(mimicR[i], mimicG[i], mimicB[i]);
			if (burningNow && i % 3 != 0) { // embers
				float f = 0.35f + 0.4f * (float) Math.sin(idleAge * 0.35 + i * 1.7);
				cr += (1.0f - cr) * f;
				cg += (0.45f - cg) * f;
				cb += (0.08f - cb) * f;
			} else if (coldNow) { // frost
				cr += (0.8f - cr) * 0.35f;
				cg += (0.93f - cg) * 0.35f;
				cb += (1.0f - cb) * 0.35f;
				if ((i * 13 + idleAge / 3) % 40 == 0) cr = cg = cb = 1f; // sparkle
			}
			if (wet > 0.01f) { // wet pixels look darker
				float d = 1f - 0.25f * Math.min(1f, wet);
				cr *= d;
				cg *= d;
				cb *= d;
			}
			r[i] += (cr - r[i]) * .22f;
			g[i] += (cg - g[i]) * .22f;
			b[i] += (cb - b[i]) * .22f;
			sz[i] += (tsz[i] - sz[i]) * .3f;
		}

		// match world lighting a little
		int lvl = mc.world.getLightLevel(BlockPos.ofFloored(px, p.getEyeY(), pz));
		light += ((0.35f + 0.65f * lvl / 15f) - light) * 0.2f;
	}

	private void updateBody(ClientPlayerEntity p) {
		SkinTextures skin = p.getSkinTextures();
		Identifier id = skin.texture();
		boolean slim = skin.model() == SkinTextures.Model.SLIM;
		if (body != null && id.equals(bodySkin) && slim == bodySlim) return;
		if (retryCooldown > 0) {
			retryCooldown--;
			return;
		}
		Template t = null;
		try {
			t = SkinSampler.sample(id, slim);
		} catch (Exception e) {
			ParticleFormClient.LOGGER.warn("Could not sample skin", e);
		}
		if (t != null) {
			body = t;
			bodyOrder = heightOrder(t);
			bodySkin = id;
			bodySlim = slim;
		} else {
			retryCooldown = 40;
		}
	}

	/** Picks the held full block, otherwise the ground under your feet. */
	private void updateDisguise(MinecraftClient mc, ClientPlayerEntity p) {
		BlockState next = heldBlock(mc, p);
		if (next == null) next = treeAbove(mc, p); // under a tree you become its leaves or logs
		if (next == null && (p.isOnGround() || disguise == null)) {
			BlockPos under = BlockPos.ofFloored(p.getX(), p.getY() - 0.2, p.getZ());
			BlockState ground = mc.world.getBlockState(under);
			if (ground.isFullCube(mc.world, under)) next = ground;
		}
		if (next == null) next = disguise != null ? disguise : Blocks.GRASS_BLOCK.getDefaultState();
		if (next.equals(disguise)) return;

		if (block == null || !next.equals(sampled)) {
			try {
				block = BlockSampler.sample(mc, next, p.getBlockPos());
				blockOrder = heightOrder(block);
				sampled = next;
			} catch (Exception e) {
				ParticleFormClient.LOGGER.warn("Could not sample block {}", next.getBlock(), e);
				block = null;
				return;
			}
		}
		if (disguise == null || next.getBlock() != disguise.getBlock()) {
			p.sendMessage(Text.literal("Disguised: ").append(next.getBlock().getName()), true);
		}
		disguise = next;
		settle = 0;
	}

	/** Particle indices sorted bottom to top (random within a height), so shapes morph smoothly. */
	private int[] heightOrder(Template t) {
		java.util.List<Integer> list = new java.util.ArrayList<>(t.count);
		for (int i = 0; i < t.count; i++) list.add(i);
		java.util.Collections.shuffle(list, rng);
		list.sort((a, c) -> Float.compare(t.y[a], t.y[c]));
		int[] out = new int[t.count];
		for (int i = 0; i < out.length; i++) out[i] = list.get(i);
		return out;
	}

	private float[][] makeCubePoints() {
		java.util.List<float[]> list = new java.util.ArrayList<>(CUBE_POINTS);
		for (int j = 0; j < GRID; j++) {
			for (int i = 0; i < GRID; i++) {
				float a = i + .5f - 8f, c = j + .5f - 8f;
				list.add(new float[] {a, 8f, c});
				list.add(new float[] {a, -8f, c});
				list.add(new float[] {a, c, 8f});
				list.add(new float[] {a, c, -8f});
				list.add(new float[] {8f, c, a});
				list.add(new float[] {-8f, c, a});
			}
		}
		java.util.Collections.shuffle(list, rng);
		list.sort((a, c) -> Float.compare(a[1], c[1]));
		return list.toArray(new float[0][]);
	}

	/** The leaves or log directly above you, if you are standing under a tree (up to 8 blocks up). */
	private static BlockState treeAbove(MinecraftClient mc, ClientPlayerEntity p) {
		BlockPos head = BlockPos.ofFloored(p.getX(), p.getY() + 1.8, p.getZ());
		for (int k = 0; k < 8; k++) {
			BlockState st = mc.world.getBlockState(head.up(k));
			if (st.isIn(BlockTags.LEAVES) || st.isIn(BlockTags.LOGS)) return st.getBlock().getDefaultState();
			if (st.isOpaque()) return null; // a roof or cave ceiling, not a tree
		}
		return null;
	}

	private static BlockState heldBlock(MinecraftClient mc, ClientPlayerEntity p) {
		ItemStack st = p.getMainHandStack();
		if (st.getItem() instanceof BlockItem bi) {
			BlockState s = bi.getBlock().getDefaultState();
			if (s.isFullCube(mc.world, p.getBlockPos())) return s;
		}
		return null;
	}

	/** Poses the skin texels: walking swing, sneak lean, and swim/crawl/elytra lean. */
	private void bodyTargets(Template t, ClientPlayerEntity p, int n) {
		double yaw = Math.toRadians(p.bodyYaw);
		float fx = (float) -Math.sin(yaw), fz = (float) Math.cos(yaw);   // forward
		float rx = (float) -Math.cos(yaw), rz = (float) -Math.sin(yaw);  // player's right

		boolean lying = p.isSwimming() || p.isFallFlying() || p.getPose() == EntityPose.SWIMMING;
		boolean sneak = p.isSneaking() && !lying;
		float lean = lying ? (float) Math.toRadians(90 + p.getPitch()) : 0f;
		float yOff = lying ? -0.7f : 0f;
		float sneakA = sneak ? 0.5f : 0f;

		float lp = p.limbAnimator.getPos();
		float ls = Math.min(1f, p.limbAnimator.getSpeed());
		float sw = MathHelper.cos(lp * 0.6662f) * 1.4f * ls * (lying ? 0.4f : 1f);
		float[] ang = new float[6];
		ang[Template.R_LEG] = sw;
		ang[Template.L_LEG] = -sw;
		ang[Template.R_ARM] = -sw * 0.7f;
		ang[Template.L_ARM] = sw * 0.7f;
		// attacking, drawing a bow, loading a crossbow and raising a trident
		int mainArm = p.getMainArm() == Arm.LEFT ? Template.L_ARM : Template.R_ARM;
		float inward = 0f; // how far the other arm reaches across your body
		int otherArm = -1;
		ItemStack using = p.isUsingItem() ? p.getActiveItem() : ItemStack.EMPTY;
		int useArm = p.getActiveHand() == Hand.MAIN_HAND ? mainArm : opposite(mainArm);
		ItemStack held = p.getMainHandStack();
		boolean loaded = held.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(held);
		float pitch = (float) Math.toRadians(p.getPitch());
		acting = false;
		if (using.getItem() instanceof TridentItem) {
			ang[useArm] = -3.3f; // arm up and back, ready to throw
			acting = true;
		} else if (using.getItem() instanceof BowItem || loaded) {
			int aim = loaded ? mainArm : useArm;
			otherArm = opposite(aim);
			ang[aim] = -1.5708f + pitch;
			ang[otherArm] = -1.5708f + pitch;
			inward = 0.55f;
			acting = true;
		} else if (using.getItem() instanceof CrossbowItem) {
			otherArm = opposite(useArm);
			float pull = Math.min(1f, p.getItemUseTime() / 25f);
			ang[useArm] = -0.9f;
			ang[otherArm] = -1.2f + pull * 0.6f;
			inward = 0.55f;
			acting = true;
		}
		float swing = p.getHandSwingProgress(1f);
		if (swing > 0f) {
			int arm = p.preferredHand == Hand.OFF_HAND ? opposite(mainArm) : mainArm;
			ang[arm] -= MathHelper.sin(MathHelper.sqrt(swing) * (float) Math.PI) * 1.8f;
			acting = true;
		}
		float[] cs = new float[6], sn = new float[6];
		for (int k = 0; k < 6; k++) {
			cs[k] = MathHelper.cos(ang[k]);
			sn[k] = MathHelper.sin(ang[k]);
		}
		float cSneak = MathHelper.cos(sneakA), sSneak = MathHelper.sin(sneakA);
		float cLean = MathHelper.cos(lean), sLean = MathHelper.sin(lean);

		double px = p.getX(), py = p.getY(), pz = p.getZ();
		for (int i = 0; i < n; i++) {
			int k = bodyOrder[i];
			float lx = t.x[k], ly = t.y[k], lz = t.z[k];
			int part = t.part[k];

			if (part == otherArm) { // hands come together in front of you
				lx -= Math.signum(lx) * inward * Math.max(0f, 22f - ly);
			}
			if (part >= Template.R_ARM) { // limb swing about shoulder / hip
				float pivY = part <= Template.L_ARM ? 22f : 12f;
				float dy = ly - pivY, dz = lz;
				ly = pivY + dy * cs[part] - dz * sn[part];
				lz = dz * cs[part] + dy * sn[part];
			}
			if (sneak && part <= Template.L_ARM) { // upper body leans forward about the hip
				float dy = ly - 12f, dz = lz;
				ly = 12f + dy * cSneak - dz * sSneak;
				lz = dz * cSneak + dy * sSneak;
			}
			if (lying) { // whole body lies along the look direction
				float dy = ly - 16f, dz = lz;
				ly = 16f + dy * cLean - dz * sLean;
				lz = dz * cLean + dy * sLean;
			}
			final float sc = p.getScale(); // tiny and giant sizes
			tx[i] = px + (rx * (lx / 16f) + fx * (lz / 16f)) * sc;
			ty[i] = py + (ly / 16f + yOff) * sc;
			tz[i] = pz + (rz * (lx / 16f) + fz * (lz / 16f)) * sc;
		}
	}

	// ---------------------------------------------------------------- armour

	/** Paints whatever armour you are wearing over your skin pixels. */
	private void dressUp(MinecraftClient mc, ClientPlayerEntity p) {
		ItemStack helmet = p.getEquippedStack(EquipmentSlot.HEAD);
		ItemStack chest = p.getEquippedStack(EquipmentSlot.CHEST);
		ItemStack legs = p.getEquippedStack(EquipmentSlot.LEGS);
		ItemStack boots = p.getEquippedStack(EquipmentSlot.FEET);
		int n = Math.min(body.count, MAX);
		for (int k = 0; k < n; k++) {
			wornR[k] = body.r[k];
			wornG[k] = body.g[k];
			wornB[k] = body.b[k];
			int part = body.part[k];
			if (part == Template.HEAD) {
				paintArmor(mc, k, helmet, false);
			} else if (part == Template.BODY) {
				if (!paintArmor(mc, k, chest, false)) paintArmor(mc, k, legs, true);
			} else if (part == Template.R_ARM || part == Template.L_ARM) {
				paintArmor(mc, k, chest, false);
			} else {
				if (!paintArmor(mc, k, boots, false)) paintArmor(mc, k, legs, true);
			}
		}
	}

	/** Colours one pixel from a piece of armour. False if that armour does not cover it. */
	private boolean paintArmor(MinecraftClient mc, int k, ItemStack stack, boolean leggings) {
		if (!(stack.getItem() instanceof ArmorItem armor)) return false;
		boolean painted = false;
		for (ArmorMaterial.Layer layer : armor.getMaterial().value().layers()) {
			NativeImage img = armorImage(mc, layer.getTexture(leggings));
			if (img == null) continue;
			int c = armorTexel(img, k); // ABGR
			if ((c >>> 24) < 128) continue;
			int tint = layer.isDyeable() ? DyedColorComponent.getColor(stack, 0xFFA06540) : 0xFFFFFFFF;
			wornR[k] = (c & 255) / 255f * (((tint >> 16) & 255) / 255f);
			wornG[k] = ((c >> 8) & 255) / 255f * (((tint >> 8) & 255) / 255f);
			wornB[k] = ((c >> 16) & 255) / 255f * ((tint & 255) / 255f);
			painted = true;
		}
		return painted;
	}

	/** The armour texture pixel that lies over skin pixel k. */
	private int armorTexel(NativeImage img, int k) {
		int part = body.part[k];
		boolean arm = part == Template.R_ARM || part == Template.L_ARM;
		boolean leg = part == Template.R_LEG || part == Template.L_LEG;
		boolean left = part == Template.L_ARM || part == Template.L_LEG;
		int u = part == Template.HEAD ? 0 : part == Template.BODY ? 16 : arm ? 40 : 0;
		int v = part == Template.HEAD ? 0 : 16;
		int w = arm || leg ? 4 : 8, h = part == Template.HEAD ? 8 : 12, d = part == Template.HEAD ? 8 : 4;

		// position inside the body part, from -1 to 1 on each axis
		float armW = bodySlim ? 3f : 4f;
		float cx = arm ? 4f + armW / 2f : leg ? 2f : 0f;
		if (left) cx = -cx;
		float cy = part == Template.HEAD ? 28f : leg ? 6f : 18f;
		float nx = (body.x[k] - cx) / ((arm ? armW : w) / 2f);
		float ny = (body.y[k] - cy) / (h / 2f);
		float nz = body.z[k] / (d / 2f);
		if (left) nx = -nx; // left limbs use the right limb's texture, mirrored

		int tu, tv;
		float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
		if (ay >= ax && ay >= az) { // top or bottom
			tu = u + d + (ny > 0 ? 0 : w) + cell((1f - nx) / 2f, w);
			tv = v + cell(ny > 0 ? (nz + 1f) / 2f : (1f - nz) / 2f, d);
		} else {
			tv = v + d + cell((1f - ny) / 2f, h);
			if (az >= ax) { // front or back
				tu = nz > 0 ? u + d + cell((1f - nx) / 2f, w) : u + 2 * d + w + cell((nx + 1f) / 2f, w);
			} else { // sides
				tu = nx > 0 ? u + cell((nz + 1f) / 2f, d) : u + d + w + cell((1f - nz) / 2f, d);
			}
		}
		int scale = Math.max(1, img.getWidth() / 64);
		return img.getColor(Math.min(img.getWidth() - 1, tu * scale + scale / 2),
			Math.min(img.getHeight() - 1, tv * scale + scale / 2));
	}

	private static int cell(float fraction, int cells) {
		return MathHelper.clamp((int) (fraction * cells), 0, cells - 1);
	}

	private NativeImage armorImage(MinecraftClient mc, Identifier id) {
		java.util.Optional<NativeImage> cached = armorImages.get(id);
		if (cached == null) {
			cached = java.util.Optional.empty();
			var resource = mc.getResourceManager().getResource(id);
			if (resource.isPresent()) {
				try (java.io.InputStream in = resource.get().getInputStream()) {
					cached = java.util.Optional.of(NativeImage.read(in));
				} catch (java.io.IOException e) {
					ParticleFormClient.LOGGER.warn("Could not read armour texture {}", id, e);
				}
			}
			armorImages.put(id, cached);
		}
		return cached.orElse(null);
	}

	private static int opposite(int arm) {
		return arm == Template.R_ARM ? Template.L_ARM : Template.R_ARM;
	}

	// ------------------------------------------------------------ block border

	/** First person: pixels along the top and bottom of the screen show which block you are. */
	private void drawBlockBorder(DrawContext context) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (eff != Form.DISGUISE || disguise == null || block == null || block.count == 0) return;
		if (mc.options.hudHidden || !mc.options.getPerspective().isFirstPerson()) return;
		int width = context.getScaledWindowWidth(), height = context.getScaledWindowHeight();
		int size = Math.max(4, width / 64);
		// the top strip uses the top of the block (grass), the bottom strip uses its sides (dirt)
		java.util.List<Integer> upper = new java.util.ArrayList<>(), lower = new java.util.ArrayList<>();
		for (int k = 0; k < block.count; k++) {
			if (block.y[k] > 7.9f) upper.add(k);
			else if (block.y[k] < 0f && block.y[k] > -7.9f) lower.add(k);
		}
		for (int row = 0; row < 4; row++) {
			for (int col = 0; col * size < width; col++) {
				int hash = ((col * 73856093) ^ (row * 19349663)) >>> 3;
				if (row > 0 && hash % 4 < row) continue; // ragged inner edge
				int x = col * size;
				pixel(context, upper, hash, x, row * size, size, row);
				int y = height - (row + 1) * size;
				boolean overHotbar = x + size > width / 2 - 96 && x < width / 2 + 96 && y < height - size;
				if (!overHotbar) pixel(context, lower, hash / 7, x, y, size, row);
			}
		}
	}

	private void pixel(DrawContext context, java.util.List<Integer> from, int hash, int x, int y, int size, int row) {
		int k = from.isEmpty() ? hash % block.count : from.get(hash % from.size());
		int alpha = 255 - row * 50;
		int colour = alpha << 24 | (int) (block.r[k] * 255) << 16 | (int) (block.g[k] * 255) << 8 | (int) (block.b[k] * 255);
		context.fill(x, y, x + size, y + size, colour);
	}

	// ----------------------------------------------------------- first-person hand

	/** True when your own arm should be drawn as pixels instead of the normal hand. */
	public boolean handActive(AbstractClientPlayerEntity player) {
		return hasForm() && body != null && player == MinecraftClient.getInstance().player;
	}

	/**
	 * Draws one arm as skin-coloured pixel cubes. Called from the hand mixin with the matrices that
	 * Minecraft sets up for the first-person arm (model space: x = player's left, y down, z backwards).
	 */
	public boolean drawHand(MatrixStack matrices, boolean right) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (body == null || mc.world == null || mc.player == null) return false;
		if (grabTicks > 0 && right == (mc.player.getMainArm() == Arm.RIGHT)) return true; // draw nothing
		int want = right ? Template.R_ARM : Template.L_ARM;
		VertexConsumer buf = pixelBuffer(mc, mc.getBufferBuilders().getEntityVertexConsumers());
		int lm = WorldRenderer.getLightmapCoordinates(mc.world, BlockPos.ofFloored(mc.player.getEyePos()));

		float h = 0.5f / 16f * 0.9f;
		for (int i = 0; i < body.count; i++) {
			if (body.part[i] != want) continue;
			// my body frame (x right, y up, z forward, pixels) -> Minecraft model space
			float cx = -body.x[i] / 16f;
			float cy = (24f - body.y[i]) / 16f;
			float cz = -body.z[i] / 16f;
			if (mimicActive) litCube(buf, matrices.peek(), cx, cy, cz, h, mimicR[i], mimicG[i], mimicB[i], lm);
			else litCube(buf, matrices.peek(), cx, cy, cz, h, wornR[i], wornG[i], wornB[i], lm);
		}
		return true;
	}

	// ------------------------------------------------------------------ weapon

	/** Draws a held weapon or tool as separate pixel cubes. False means: draw it the normal way. */
	public boolean drawWeapon(LivingEntity entity, ItemStack stack, ModelTransformationMode mode, boolean leftHanded,
			MatrixStack matrices, VertexConsumerProvider consumers, int lm) {
		// the held item is hidden too while your hand is the giant one
		if (grabTicks > 0 && mode.isFirstPerson() && entity == MinecraftClient.getInstance().player
				&& leftHanded == (MinecraftClient.getInstance().player.getMainArm() == Arm.LEFT)) return true;
		MinecraftClient mc = MinecraftClient.getInstance();
		if (!hasForm() || entity != mc.player || !mode.isFirstPerson()) return false;
		if (!isWeapon(stack)) return false;
		boolean trident = stack.getItem() instanceof TridentItem;
		BakedModel model = mc.getItemRenderer().getModel(stack, mc.world, entity, entity.getId());
		// the trident has a special 3D model, so hold its picture the way a sword is held
		BakedModel pose = trident
			? mc.getItemRenderer().getModel(new ItemStack(Items.IRON_SWORD), mc.world, entity, entity.getId())
			: model;

		matrices.push();
		pose.getTransformation().getTransformation(mode).apply(leftHanded, matrices);
		matrices.translate(-0.5f, -0.5f, -0.5f);
		itemPixels(pixelBuffer(mc, consumers), matrices.peek(), model, lm,
			!(stack.getItem() instanceof RangedWeaponItem));
		matrices.pop();
		return true;
	}

	private static boolean isWeapon(ItemStack stack) {
		return stack.getItem() instanceof TridentItem || stack.getItem() instanceof SwordItem
			|| stack.getItem() instanceof MiningToolItem || stack.getItem() instanceof RangedWeaponItem
			|| stack.getItem() instanceof MaceItem;
	}

	/** One small cube for every solid pixel of the item's picture, in a 1 x 1 square. */
	private static void itemPixels(VertexConsumer buf, MatrixStack.Entry entry, BakedModel model, int lm,
			boolean moving) {
		SpriteContents contents = model.getParticleSprite().getContents();
		NativeImage img = ((SpriteContentsAccessor) (Object) contents).particleform$getImage();
		int w = contents.getWidth(), h = contents.getHeight();
		float half = 0.5f / w * 0.85f;
		// weapon pixels drift a little, like your body pixels. Bows and crossbows stay still.
		MinecraftClient mc = MinecraftClient.getInstance();
		float drift = moving && mc.world != null ? 0.28f / w : 0f;
		float time = mc.world == null ? 0f : mc.world.getTime() % 24000L + mc.getRenderTickCounter().getTickDelta(false);
		for (int j = 0; j < h; j++) {
			for (int i = 0; i < w; i++) {
				int c = img.getColor(i, j); // ABGR, first animation frame
				if ((c >>> 24) < 16) continue;
				float phase = i * 2.4f + j * 4.1f; // every pixel moves at its own point in the cycle
				float mx = drift * MathHelper.sin(time * 0.35f + phase);
				float my = drift * MathHelper.sin(time * 0.29f + phase * 1.7f);
				float mz = drift * 1.4f * MathHelper.sin(time * 0.41f + phase * 2.3f);
				litCube(buf, entry, (i + .5f) / w + mx, 1f - (j + .5f) / h + my, 0.5f + mz, half,
					(c & 255) / 255f, ((c >> 8) & 255) / 255f, ((c >> 16) & 255) / 255f, lm);
			}
		}
	}

	/** Third person: puts the pixel weapon in the hand of your pixel body. */
	private void drawHeldInWorld(MinecraftClient mc, MatrixStack matrices, VertexConsumerProvider consumers,
			Vec3d cam, float delta) {
		ClientPlayerEntity p = mc.player;
		if (p == null || body == null || eff != Form.SWARM || boatTicks > 0 || p.getAbilities().flying) return;
		ItemStack stack = p.getMainHandStack();
		if (!isWeapon(stack)) return;

		// find the hand: the lowest pixels of the arm that holds the item
		int arm = p.getMainArm() == Arm.LEFT ? Template.L_ARM : Template.R_ARM;
		double hx = 0, hy = 0, hz = 0;
		int found = 0;
		for (int i = 0; i < active; i++) {
			int k = bodyOrder[i];
			if (body.part[k] != arm || body.y[k] > 14f || isAway(i)) continue;
			hx += ox[i] + (x[i] - ox[i]) * delta;
			hy += oy[i] + (y[i] - oy[i]) * delta;
			hz += oz[i] + (z[i] - oz[i]) * delta;
			found++;
		}
		if (found == 0) return;

		boolean trident = stack.getItem() instanceof TridentItem;
		boolean ranged = stack.getItem() instanceof RangedWeaponItem;
		BakedModel model = mc.getItemRenderer().getModel(stack, mc.world, p, p.getId());
		float yaw = MathHelper.lerpAngleDegrees(delta, p.prevBodyYaw, p.bodyYaw);
		float size = trident ? 1.2f : 0.85f;
		float grip = ranged ? 0.5f : trident ? 0.4f : 0.2f; // where the hand sits on the picture

		matrices.push();
		matrices.translate(hx / found - cam.x, hy / found - cam.y, hz / found - cam.z);
		matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-yaw - 90f)); // picture faces forward
		// turn the weapon with the arm; when aiming or throwing, point it where you look
		float turn;
		boolean using = p.isUsingItem() && p.getActiveHand() == Hand.MAIN_HAND;
		boolean aiming = ranged && (using && stack.getItem() instanceof BowItem
			|| stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack));
		if (trident && using) {
			turn = -45f - p.getPitch();
		} else if (aiming) {
			turn = -135f - p.getPitch();
			grip = 0.5f;
		} else {
			float swing = p.getHandSwingProgress(delta);
			turn = (float) Math.toDegrees(MathHelper.sin(MathHelper.sqrt(swing) * (float) Math.PI) * 1.8f);
			if (p.preferredHand == Hand.OFF_HAND) turn = 0f;
		}
		matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(turn));
		matrices.scale(size, size, size);
		matrices.translate(-grip, -grip, -0.5f);
		int lm = WorldRenderer.getLightmapCoordinates(mc.world, BlockPos.ofFloored(p.getEyePos()));
		itemPixels(pixelBuffer(mc, consumers), matrices.peek(), model, lm,
			!(stack.getItem() instanceof RangedWeaponItem));
		matrices.pop();
		if (consumers instanceof VertexConsumerProvider.Immediate immediate) {
			immediate.draw(RenderLayer.getEntityCutoutNoCull(WHITE_ID));
		}
	}

	/** Draws through Minecraft's own entity pipeline, with a plain white texture that the colour tints. */
	private VertexConsumer pixelBuffer(MinecraftClient mc, VertexConsumerProvider consumers) {
		if (!whiteReady) {
			NativeImage white = new NativeImage(1, 1, false);
			white.setColor(0, 0, 0xFFFFFFFF);
			mc.getTextureManager().registerTexture(WHITE_ID, new NativeImageBackedTexture(white));
			whiteReady = true;
		}
		return consumers.getBuffer(RenderLayer.getEntityCutoutNoCull(WHITE_ID));
	}

	private static void litCube(VertexConsumer buf, MatrixStack.Entry e, float cx, float cy, float cz, float h,
			float r, float g, float b, int lm) {
		float x0 = cx - h, x1 = cx + h, y0 = cy - h, y1 = cy + h, z0 = cz - h, z1 = cz + h;
		litQuad(buf, e, new float[] {x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1}, 0, 1, 0, r, g, b, lm);
		litQuad(buf, e, new float[] {x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1}, 0, -1, 0, r, g, b, lm);
		litQuad(buf, e, new float[] {x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1}, -1, 0, 0, r, g, b, lm);
		litQuad(buf, e, new float[] {x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1}, 1, 0, 0, r, g, b, lm);
		litQuad(buf, e, new float[] {x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0}, 0, 0, -1, r, g, b, lm);
		litQuad(buf, e, new float[] {x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1}, 0, 0, 1, r, g, b, lm);
	}

	private static void litQuad(VertexConsumer buf, MatrixStack.Entry e, float[] v,
			float nx, float ny, float nz, float r, float g, float b, int lm) {
		for (int k = 0; k < 12; k += 3) {
			buf.vertex(e.getPositionMatrix(), v[k], v[k + 1], v[k + 2]).color(r, g, b, 1f).texture(0.5f, 0.5f)
				.overlay(OverlayTexture.DEFAULT_UV).light(lm).normal(e, nx, ny, nz);
		}
	}

	// ------------------------------------------------------- hits, fire, cold, drips, size, bridge

	/** Hits knock pixels off you, dying scatters you, fire and cold change your colours, and water drips off you. */
	private void reactions(MinecraftClient mc, ClientPlayerEntity p) {
		boolean dead = p.isDead() || p.getHealth() <= 0f;
		if (dead && !dyingNow) {
			deathY = p.getY();
			scatter(0.6f);
		}
		if (!dead && dyingNow) hasLast = false; // after you respawn, your pixels fly back to you
		dyingNow = dead;

		if (!dead && p.hurtTime > prevHurt) popPixels(0.35f);
		prevHurt = p.hurtTime;

		burningNow = !dead && p.isOnFire();
		BlockState ground = mc.world.getBlockState(BlockPos.ofFloored(p.getX(), p.getY() - 0.2, p.getZ()));
		coldNow = !dead && !burningNow
			&& (p.getFrozenTicks() > 20 || ground.isIn(BlockTags.ICE) || ground.isIn(BlockTags.SNOW));

		boolean rainy = mc.world.isRaining() && mc.world.isSkyVisible(p.getBlockPos());
		if (p.isTouchingWater() || rainy) wet = 1f;
		else wet = Math.max(0f, wet - 0.004f);
		if (burningNow) wet = 0f;

		if (active > 0 && haveForm) {
			int i = rng.nextInt(active);
			if (burningNow && rng.nextFloat() < 0.5f) {
				mc.world.addParticle(ParticleTypes.FLAME, x[i], y[i], z[i], 0, 0.02, 0);
			} else if (coldNow && rng.nextFloat() < 0.3f) {
				mc.world.addParticle(ParticleTypes.SNOWFLAKE, x[i], y[i], z[i], 0, -0.01, 0);
			}
			if (wet > 0.05f && rng.nextFloat() < wet * 0.4f) {
				mc.world.addParticle(ParticleTypes.FALLING_WATER, x[i], y[i], z[i], 0, 0, 0);
			}
		}
	}

	/** Some of your pixels pop off and fly back, the way a hit feels. */
	private void popPixels(float power) {
		for (int i = 0; i < active; i++) {
			float k = rng.nextFloat() < 0.2f ? 3f : 1f;
			vx[i] += (rng.nextFloat() - .5f) * power * k;
			vy[i] += (rng.nextFloat() - .5f) * power * k;
			vz[i] += (rng.nextFloat() - .5f) * power * k;
		}
	}

	/** The glowing parts of some mobs: eyes, chests and fire shine at full brightness, even in the dark. */
	private boolean glowPixel(float r, float g, float b) {
		EntityType<?> t = mimicType;
		if (t == null) return false;
		if (t == EntityType.BLAZE || t == EntityType.MAGMA_CUBE) return r > 0.6f && g > 0.3f;
		if (t == EntityType.GLOW_SQUID || t == EntityType.ALLAY) return b > 0.45f;
		if (t == EntityType.WARDEN) return g > 0.55f && b > 0.55f && r < 0.5f;
		if (t == EntityType.SPIDER || t == EntityType.CAVE_SPIDER) return r > 0.55f && g < 0.25f && b < 0.25f;
		if (t == EntityType.ENDERMAN) return r > 0.55f && b > 0.55f && g < 0.45f;
		return false;
	}

	/** Moves the pixels that fly from your body to the bridge, and brings borrowed pixels back. */
	private void bridgeFlow() {
		for (int i = 0; i < active; i++) {
			if (borrowed[i] > 0) borrowed[i]--;
		}
		java.util.Iterator<double[]> it = flyers.iterator();
		while (it.hasNext()) {
			double[] f = it.next();
			double dx = f[3] - f[0], dy = f[4] - f[1], dz = f[5] - f[2];
			double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (d < 0.08) { // arrived: it stays as part of the bridge and fades
				trail.add(new double[] {f[3], f[4], f[5], f[6], f[7], f[8], TRAIL_LIFE + 15 - rng.nextInt(8)});
				it.remove();
				continue;
			}
			double step = Math.min(d, 0.12 + d * 0.2);
			f[0] += dx / d * step;
			f[1] += dy / d * step;
			f[2] += dz / d * step;
			trail.add(new double[] {f[0], f[1], f[2], f[6], f[7], f[8], 4}); // a short streak while it flies
		}
		while (trail.size() > MAX_TRAIL) trail.removeFirst();
	}

	/** Hold ; in Swarm form to walk on a bridge of pixels at the height you started. Let go and you fall. */
	private void bridgeKey(MinecraftClient mc, ClientPlayerEntity p) {
		bridgeFlow();
		boolean down = mc.currentScreen == null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), GLFW.GLFW_KEY_SEMICOLON);
		if (!down || !haveForm || form != Form.SWARM || mimicActive || p.getAbilities().flying || p.isTouchingWater()) {
			bridgeY = Double.NaN;
			return;
		}
		if (Double.isNaN(bridgeY)) bridgeY = p.getY();
		Vec3d v = p.getVelocity();
		if (p.getY() <= bridgeY + 0.05 && v.y <= 0.0) { // stand on it
			p.setPosition(p.getX(), bridgeY, p.getZ());
			p.setVelocity(v.x, 0.0, v.z);
			p.setOnGround(true);
			p.fallDistance = 0f;
			MinecraftServer server = mc.getServer();
			if (server != null) {
				final java.util.UUID id = p.getUuid();
				server.execute(() -> {
					ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
					if (sp != null) sp.fallDistance = 0f;
				});
			}
		}
		// pixels leave your body, fly out and settle as the bridge (only for show: they cost nothing)
		if (active > 0) {
			for (int k = 0; k < 10 && flyers.size() < 150; k++) {
				int i = rng.nextInt(active);
				if (borrowed[i] > 0 || isAway(i) || isLost(i) || sz[i] < 0.02f) continue;
				borrowed[i] = 20; // hidden from your body for a moment
				double ahead = rng.nextDouble() * 6.0; // the bridge grows in the direction you walk
				double gx = p.getX() + v.x * ahead + (rng.nextDouble() - .5) * 1.2;
				double gz = p.getZ() + v.z * ahead + (rng.nextDouble() - .5) * 1.2;
				flyers.add(new double[] {x[i], y[i], z[i], gx, bridgeY - 0.03, gz, r[i], g[i], b[i]});
			}
		}
	}

	/** ] cycles your size in Swarm form: normal, tiny, giant. Single player only. */
	private void sizeKey(MinecraftClient mc, ClientPlayerEntity p) {
		boolean down = keyDown(mc, GLFW.GLFW_KEY_RIGHT_BRACKET);
		boolean pressed = down && !sizeWas;
		sizeWas = down;
		if (!pressed) return;
		if (form != Form.SWARM || mimicActive || eff != Form.SWARM) {
			p.sendMessage(Text.literal("Size changes work in Swarm form (G), not as a block or a mob"), true);
			return;
		}
		setSize(mc, p, (sizeStage + 1) % 3);
	}

	private void setSize(MinecraftClient mc, ClientPlayerEntity p, int stage) {
		MinecraftServer server = mc.getServer();
		if (server == null) {
			sizeStage = 0;
			p.sendMessage(Text.literal("Size changes work in single player only"), true);
			return;
		}
		sizeStage = stage;
		final double scale = stage == 1 ? 0.3 : stage == 2 ? 2.5 : 1.0;
		final java.util.UUID id = p.getUuid();
		server.execute(() -> {
			ServerPlayerEntity sp = server.getPlayerManager().getPlayer(id);
			if (sp == null) return;
			EntityAttributeInstance inst = sp.getAttributeInstance(EntityAttributes.GENERIC_SCALE);
			if (inst != null) inst.setBaseValue(scale);
		});
		p.sendMessage(Text.literal(stage == 1 ? "Tiny" : stage == 2 ? "Giant" : "Normal size"), true);
	}

	// ------------------------------------------------------------------ trails

	/** While you are in a pixel form, your flying arrows and tridents shed pixels in your colours. */
	private void updateTrails(MinecraftClient mc, ClientPlayerEntity p) {
		trail.removeIf(t -> --t[6] <= 0);
		if (form == Form.HUMAN || body == null || body.count == 0) return;
		for (Entity e : mc.world.getEntities()) {
			if (!(e instanceof PersistentProjectileEntity shot) || shot.getOwner() != p) continue;
			double dx = e.getX() - e.prevX, dy = e.getY() - e.prevY, dz = e.getZ() - e.prevZ;
			double moved = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (moved < 0.1) continue; // stuck in something
			int count = Math.min(30, (int) (moved / 0.12) + 1);
			for (int k = 0; k < count; k++) {
				double along = (k + rng.nextDouble()) / count;
				int c = rng.nextInt(Math.min(body.count, MAX));
				trail.add(new double[] {
					e.prevX + dx * along + (rng.nextDouble() - .5) * 0.2,
					e.prevY + dy * along + (rng.nextDouble() - .5) * 0.2,
					e.prevZ + dz * along + (rng.nextDouble() - .5) * 0.2,
					wornR[c], wornG[c], wornB[c], TRAIL_LIFE - rng.nextInt(8)});
			}
		}
		while (trail.size() > MAX_TRAIL) trail.removeFirst();
	}

	private void drawTrails(MatrixStack matrices, Vec3d cam) {
		if (trail.isEmpty()) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);
		for (double[] t : trail) {
			float h = (float) (0.04 * Math.min(1.0, t[6] / TRAIL_LIFE)); // shrinks as it fades
			cube(buf, m, (float) (t[0] - cam.x), (float) (t[1] - cam.y), (float) (t[2] - cam.z), h,
				(float) t[3] * light, (float) t[4] * light, (float) t[5] * light);
		}
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	/** A small cube with all six faces (the hand has no fixed camera direction to cull against). */
	private static void cube(BufferBuilder buf, Matrix4f m, float cx, float cy, float cz, float h,
			float cr, float cg, float cb) {
		quad(buf, m, cx - h, cy + h, cz - h, cx + h, cy + h, cz - h, cx + h, cy + h, cz + h, cx - h, cy + h, cz + h, cr, cg, cb, 0.5f);
		quad(buf, m, cx - h, cy - h, cz - h, cx + h, cy - h, cz - h, cx + h, cy - h, cz + h, cx - h, cy - h, cz + h, cr, cg, cb, 1.0f);
		quad(buf, m, cx - h, cy - h, cz - h, cx - h, cy + h, cz - h, cx - h, cy + h, cz + h, cx - h, cy - h, cz + h, cr, cg, cb, 0.7f);
		quad(buf, m, cx + h, cy - h, cz - h, cx + h, cy + h, cz - h, cx + h, cy + h, cz + h, cx + h, cy - h, cz + h, cr, cg, cb, 0.7f);
		quad(buf, m, cx - h, cy - h, cz - h, cx + h, cy - h, cz - h, cx + h, cy + h, cz - h, cx - h, cy + h, cz - h, cr, cg, cb, 0.85f);
		quad(buf, m, cx - h, cy - h, cz + h, cx + h, cy - h, cz + h, cx + h, cy + h, cz + h, cx - h, cy + h, cz + h, cr, cg, cb, 0.85f);
	}

	// ---------------------------------------------------------------- render

	private boolean solid() {
		return eff == Form.DISGUISE && disguise != null && cell != null && settle >= SETTLE_TICKS && melt <= 0f
			&& stormTicks <= 0 && burstTicks <= 0 && spearTicks <= 0 && grabTicks <= 0;
	}

	/**
	 * Runs before water is drawn, so water never hides the particles. Once a disguise has settled,
	 * the real block is drawn instead so it blends into the world.
	 */
	public void renderBlock(MinecraftClient mc, MatrixStack matrices, VertexConsumerProvider consumers,
			Vec3d cam, boolean firstPerson) {
		if (mc.world == null) return;
		drawAnchor(mc, matrices, consumers, cam);
		drawCopies(matrices, cam);
		drawTrails(matrices, cam);
		drawFlightTrail(matrices, cam);
		drawMoves(matrices, cam);
		drawCloud(matrices, cam, mc.getRenderTickCounter().getTickDelta(false));
		drawDefence(mc, matrices, cam, mc.getRenderTickCounter().getTickDelta(false));
		drawMoveViews(mc, matrices, cam, firstPerson);
		if (firstPerson || !haveForm) return;
		if (!solid()) {
			drawParticles(matrices, cam, mc.getRenderTickCounter().getTickDelta(false));
			drawHeldInWorld(mc, matrices, consumers, cam, mc.getRenderTickCounter().getTickDelta(false));
			return;
		}
		drawRealBlock(mc, matrices, consumers, cam, disguise, cell, 0.0);
	}

	/** The block left behind with J: a complete real block, so no pixels are missing from it. */
	private void drawAnchor(MinecraftClient mc, MatrixStack matrices, VertexConsumerProvider consumers, Vec3d cam) {
		float t = mc.world.getTime() + mc.getRenderTickCounter().getTickDelta(false);
		for (int k = 0; k < anchorPositions.size(); k++) {
			// a slow bob so your blocks can be told apart from real ones
			if (anchorSolid.get(k)[0] == 2) continue; // the real block is in the world now
			double lift = Math.sin(t * 0.12 + k * 1.7) * 0.035;
			drawRealBlock(mc, matrices, consumers, cam, anchorStates.get(k), anchorPositions.get(k), lift);
		}
	}

	private static void drawRealBlock(MinecraftClient mc, MatrixStack matrices, VertexConsumerProvider consumers,
			Vec3d cam, BlockState state, BlockPos pos, double lift) {
		RenderLayer layer = RenderLayers.getMovingBlockLayer(state);
		matrices.push();
		matrices.translate(pos.getX() - cam.x, pos.getY() - cam.y + lift, pos.getZ() - cam.z);
		mc.getBlockRenderManager().renderBlock(state, pos, mc.world, matrices,
			consumers.getBuffer(layer), false, net.minecraft.util.math.random.Random.create(42L));
		matrices.pop();
		if (consumers instanceof VertexConsumerProvider.Immediate immediate) immediate.draw(layer);
	}

	/** Nothing to draw this late in the frame; see renderBlock. */
	public void render(MatrixStack matrices, Vec3d cam, float delta, boolean firstPerson) {
	}

	/** The still pixel copies you left behind. */
	private void drawCopies(MatrixStack matrices, Vec3d cam) {
		if (copies.isEmpty()) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);

		for (Copy c : copies) {
			for (int i = 0; i < c.n; i++) {
				float cx = (float) (c.x[i] - cam.x);
				float cy = (float) (c.y[i] - cam.y);
				float cz = (float) (c.z[i] - cam.z);
				float h = c.size[i] * (1f / 16f) * 0.5f;
				float cr = c.r[i] * light, cg = c.g[i] * light, cb = c.b[i] * light;

				if (cy < 0) quad(buf, m, cx - h, cy + h, cz - h, cx + h, cy + h, cz - h, cx + h, cy + h, cz + h, cx - h, cy + h, cz + h, cr, cg, cb, 1.0f);
				else quad(buf, m, cx - h, cy - h, cz - h, cx + h, cy - h, cz - h, cx + h, cy - h, cz + h, cx - h, cy - h, cz + h, cr, cg, cb, 0.5f);

				float sx = cx < 0 ? cx + h : cx - h;
				quad(buf, m, sx, cy - h, cz - h, sx, cy + h, cz - h, sx, cy + h, cz + h, sx, cy - h, cz + h, cr, cg, cb, 0.6f);

				float szz = cz < 0 ? cz + h : cz - h;
				quad(buf, m, cx - h, cy - h, szz, cx + h, cy - h, szz, cx + h, cy + h, szz, cx - h, cy + h, szz, cr, cg, cb, 0.8f);
			}
		}

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	private void drawParticles(MatrixStack matrices, Vec3d cam, float delta) {
		if (active == 0) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);

		// a zero-area quad guarantees the buffer is never empty
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);

		for (int i = 0; i < active; i++) {
			if (isAway(i) || isLost(i) || borrowed[i] > 0) continue; // out in blocks you left behind, used up by flying, or building the bridge
			if (sz[i] < 0.02f) continue;
			float cx = (float) (ox[i] + (x[i] - ox[i]) * delta - cam.x);
			float cy = (float) (oy[i] + (y[i] - oy[i]) * delta - cam.y);
			float cz = (float) (oz[i] + (z[i] - oz[i]) * delta - cam.z);

			float h = sz[i] * (1f / 16f) * 0.5f;
			float lt = glowing[i] ? 1f : light; // glowing parts shine in the dark
			float cr = r[i] * lt, cg = g[i] * lt, cb = b[i] * lt;

			// only the faces turned towards the camera
			if (cy < 0) quad(buf, m, cx - h, cy + h, cz - h, cx + h, cy + h, cz - h, cx + h, cy + h, cz + h, cx - h, cy + h, cz + h, cr, cg, cb, 1.0f);
			else quad(buf, m, cx - h, cy - h, cz - h, cx + h, cy - h, cz - h, cx + h, cy - h, cz + h, cx - h, cy - h, cz + h, cr, cg, cb, 0.5f);

			float sx = cx < 0 ? cx + h : cx - h;
			quad(buf, m, sx, cy - h, cz - h, sx, cy + h, cz - h, sx, cy + h, cz + h, sx, cy - h, cz + h, cr, cg, cb, 0.6f);

			float szz = cz < 0 ? cz + h : cz - h;
			quad(buf, m, cx - h, cy - h, szz, cx + h, cy - h, szz, cx + h, cy + h, szz, cx - h, cy + h, szz, cr, cg, cb, 0.8f);
		}

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	private static void quad(BufferBuilder buf, Matrix4f m,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float x3, float y3, float z3, float x4, float y4, float z4,
			float r, float g, float b, float shade) {
		float rr = r * shade, gg = g * shade, bb = b * shade;
		buf.vertex(m, x1, y1, z1).color(rr, gg, bb, 1f);
		buf.vertex(m, x2, y2, z2).color(rr, gg, bb, 1f);
		buf.vertex(m, x3, y3, z3).color(rr, gg, bb, 1f);
		buf.vertex(m, x4, y4, z4).color(rr, gg, bb, 1f);
	}
}
