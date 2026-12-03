/*
 * main-android.c -- Zangband front end for the Android app.
 *
 * The game runs on its own thread (started from Kotlin via nativeRun).
 * It never draws anything itself: on every screen refresh we copy the
 * terminal's screen buffer (text + tile codes) into a frame that the
 * Kotlin GameView reads and draws with the Crawl tile sheet.
 *
 * Input comes from Kotlin through a small event queue: key presses,
 * map taps (walk / travel), long-presses (describe a square) and
 * "save now" requests.  Tap-to-travel runs here, on the game thread,
 * so it can read the map safely and stop when disturb() is called.
 */

#include "angband.h"

#include <jni.h>
#include <pthread.h>
#include <unistd.h>
#include <string.h>
#include <android/log.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "zangband", __VA_ARGS__)

#define TERM_W 80
#define TERM_H 24

/* ------------------------------------------------------------------ */
/* JNI glue                                                           */

static JNIEnv *genv = NULL;		/* game thread's env */
static jclass game_cls = NULL;
static jmethodID mid_on_frame, mid_on_text, mid_on_quit, mid_on_sound;

static void java_text(int kind, cptr msg)
{
	jstring s;
	if (!genv || !game_cls) return;
	s = (*genv)->NewStringUTF(genv, msg ? msg : "");
	(*genv)->CallStaticVoidMethod(genv, game_cls, mid_on_text, kind, s);
	(*genv)->DeleteLocalRef(genv, s);
}

static void java_sound(int id)
{
	if (!genv || !game_cls || !mid_on_sound) return;
	(*genv)->CallStaticVoidMethod(genv, game_cls, mid_on_sound, id);
}

/* ------------------------------------------------------------------ */
/* Event queue (Kotlin threads -> game thread)                        */

enum { EV_KEY = 0, EV_TAP = 1, EV_LOOK = 2, EV_SAVE = 3, EV_STOP = 4 };

typedef struct { int type, a, b; } ev_t;

#define QSIZE 512
static ev_t queue[QSIZE];
static int q_head = 0, q_tail = 0;
static pthread_mutex_t q_mx = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t q_cv = PTHREAD_COND_INITIALIZER;

static void push_event(int type, int a, int b)
{
	pthread_mutex_lock(&q_mx);
	if ((q_head + 1) % QSIZE != q_tail)
	{
		queue[q_head].type = type;
		queue[q_head].a = a;
		queue[q_head].b = b;
		q_head = (q_head + 1) % QSIZE;
	}
	pthread_cond_signal(&q_cv);
	pthread_mutex_unlock(&q_mx);
}

static bool pop_event(ev_t *ev, bool wait)
{
	bool got = FALSE;
	pthread_mutex_lock(&q_mx);
	while (wait && q_head == q_tail) pthread_cond_wait(&q_cv, &q_mx);
	if (q_head != q_tail)
	{
		*ev = queue[q_tail];
		q_tail = (q_tail + 1) % QSIZE;
		got = TRUE;
	}
	pthread_mutex_unlock(&q_mx);
	return got;
}

/* ------------------------------------------------------------------ */
/* Frame (game thread -> UI thread)                                   */

/*
 * Per cell 4 bytes: attr, char, terrain attr, terrain char.
 * Context ints for the UI (see fill_context).
 */
#define CTX_SIZE 13
static unsigned char frame[TERM_H * TERM_W * 4];
static int frame_ctx[CTX_SIZE];
static int frame_version = 0;
static pthread_mutex_t f_mx = PTHREAD_MUTEX_INITIALIZER;

/* Map square shown at term (tx, ty) */
static void term_to_map(int tx, int ty, int *x, int *y)
{
	*x = tx - COL_MAP + p_ptr->panel_x1;
	*y = ty - ROW_MAP + p_ptr->panel_y1;
}

static bool map_ok(int x, int y)
{
	return (character_dungeon && in_boundsp(x, y));
}

static void fill_context(int *ctx)
{
	int i;
	for (i = 0; i < CTX_SIZE; i++) ctx[i] = 0;

	ctx[0] = -1;
	ctx[1] = -1;
	if (!character_dungeon) return;

	/* Player position on screen */
	ctx[0] = p_ptr->px - p_ptr->panel_x1 + COL_MAP;
	ctx[1] = p_ptr->py - p_ptr->panel_y1 + ROW_MAP;

	/* What the player is standing on: 1 down stairs, 2 up stairs */
	{
		cave_type *c_ptr = area(p_ptr->px, p_ptr->py);
		if (c_ptr->feat == FEAT_MORE) ctx[2] = 1;
		else if (c_ptr->feat == FEAT_LESS) ctx[2] = 2;
		/* 3: a shop or building door */
		else if (field_is_type(c_ptr, FTYPE_BUILD)) ctx[2] = 3;

		/* Something to pick up */
		if (c_ptr->o_idx) ctx[3] = 1;
	}

	/* Closed doors next to the player */
	{
		int d;
		for (d = 0; d < 8; d++)
		{
			int x = p_ptr->px + ddx_ddd[d];
			int y = p_ptr->py + ddy_ddd[d];
			if (!in_boundsp(x, y)) continue;
			if (area(x, y)->feat == FEAT_CLOSED) ctx[4]++;

			/* 12: a free square to step onto (direction key), for "Enter" */
			if (!ctx[12] && cave_empty_grid(area(x, y)) && !is_build(area(x, y)))
				ctx[12] = '0' + ddd[d];
		}
	}

	/* Waiting for a command (not inside a menu or prompt) */
	ctx[5] = p_ptr->cmd.inkey_flag ? 1 : 0;
	ctx[6] = p_ptr->depth;
	ctx[7] = p_ptr->chp;
	ctx[8] = p_ptr->mhp;
	ctx[9] = character_icky;
}

static void publish_frame(void)
{
	term_win *scr = Term->scr;
	int x, y;

	pthread_mutex_lock(&f_mx);
	for (y = 0; y < TERM_H; y++)
	{
		for (x = 0; x < TERM_W; x++)
		{
			unsigned char *p = &frame[(y * TERM_W + x) * 4];
			p[0] = scr->a[y][x];
			p[1] = (unsigned char)scr->c[y][x];
			p[2] = scr->ta[y][x];
			p[3] = (unsigned char)scr->tc[y][x];
		}
	}
	fill_context(frame_ctx);
	frame_ctx[10] = scr->cx;
	frame_ctx[11] = scr->cy;
	frame_version++;
	pthread_mutex_unlock(&f_mx);

	if (genv && game_cls)
		(*genv)->CallStaticVoidMethod(genv, game_cls, mid_on_frame);
}

/* ------------------------------------------------------------------ */
/* Tap-to-travel                                                      */

#define TR_R 64						/* search radius around the player */
#define TR_N (TR_R * 2 + 1)
static s16b tr_dist[TR_N][TR_N];

static bool travel_on = FALSE;
static int travel_x, travel_y;		/* destination */
static int travel_ex, travel_ey;	/* where the last step should have taken us */
static int travel_steps;

/* Can the player (as far as they know) walk through this square? */
static bool tr_passable(int x, int y)
{
	pcave_type *pc_ptr;
	cave_type *c_ptr;
	byte feat;

	if (!in_boundsp(x, y)) return (FALSE);
	pc_ptr = parea(x, y);
	feat = pc_ptr->feat;

	/* Unknown squares: don't plan through them */
	if (feat == FEAT_NONE) return (FALSE);

	/* Closed doors are fine, we open them on the way */
	if (feat == FEAT_CLOSED) return (TRUE);
	if (f_info[feat].flags & FF_BLOCK) return (FALSE);

	/* Don't walk through visible monsters */
	c_ptr = area(x, y);
	if (c_ptr->m_idx && m_list[c_ptr->m_idx].ml) return (FALSE);

	return (TRUE);
}

/*
 * Breadth-first distances from the destination, so each step can just
 * move to the neighbour with the smallest distance.
 */
static bool travel_plan(void)
{
	int qx[TR_N * TR_N / 2], qy[TR_N * TR_N / 2];
	int head = 0, tail = 0;
	int ox = p_ptr->px - TR_R, oy = p_ptr->py - TR_R;
	int i, j, d;

	for (i = 0; i < TR_N; i++)
		for (j = 0; j < TR_N; j++) tr_dist[i][j] = -1;

	if (travel_x - ox < 0 || travel_x - ox >= TR_N ||
		travel_y - oy < 0 || travel_y - oy >= TR_N) return (FALSE);

	tr_dist[travel_y - oy][travel_x - ox] = 0;
	qx[tail] = travel_x;
	qy[tail++] = travel_y;

	while (head < tail)
	{
		int x = qx[head], y = qy[head++];
		int nd = tr_dist[y - oy][x - ox] + 1;

		for (d = 0; d < 8; d++)
		{
			int nx = x + ddx_ddd[d], ny = y + ddy_ddd[d];
			if (nx - ox < 0 || nx - ox >= TR_N || ny - oy < 0 || ny - oy >= TR_N) continue;
			if (tr_dist[ny - oy][nx - ox] >= 0) continue;

			/* The player's own square is always reachable */
			if (!(nx == p_ptr->px && ny == p_ptr->py) && !tr_passable(nx, ny)) continue;

			tr_dist[ny - oy][nx - ox] = nd;
			if (tail < (int)(sizeof(qx) / sizeof(qx[0])))
			{
				qx[tail] = nx;
				qy[tail++] = ny;
			}
		}
	}

	return (tr_dist[TR_R][TR_R] > 0);
}

/* Direction key (1-9 keypad layout) from (dx, dy) */
static int dir_key(int dx, int dy)
{
	static const int keys[3][3] = { {'7', '8', '9'}, {'4', '5', '6'}, {'1', '2', '3'} };
	return keys[dy + 1][dx + 1];
}

static void travel_stop(void)
{
	travel_on = FALSE;
}

/* Queue the next travel step. Returns TRUE if a key was queued. */
static bool travel_step(void)
{
	int d, best = -1, bd = 32767;
	int ox, oy, x, y;

	if (!travel_on) return (FALSE);

	/* Something happened (monster came into view, damage, ...) */
	if (travel_disturbed && travel_steps > 0)
	{
		travel_stop();
		return (FALSE);
	}

	/* Last step didn't work (blocked, door stuck, ...) */
	if (travel_steps > 0 && (p_ptr->px != travel_ex || p_ptr->py != travel_ey))
	{
		travel_stop();
		return (FALSE);
	}

	/* Arrived */
	if (p_ptr->px == travel_x && p_ptr->py == travel_y)
	{
		travel_stop();
		return (FALSE);
	}

	/* Re-plan every step (the map may have changed) */
	if (!travel_plan())
	{
		travel_stop();
		return (FALSE);
	}

	ox = p_ptr->px - TR_R;
	oy = p_ptr->py - TR_R;
	for (d = 0; d < 8; d++)
	{
		int nx = p_ptr->px + ddx_ddd[d], ny = p_ptr->py + ddy_ddd[d];
		int v;
		if (nx - ox < 0 || nx - ox >= TR_N || ny - oy < 0 || ny - oy >= TR_N) continue;
		v = tr_dist[ny - oy][nx - ox];
		if (v >= 0 && v < bd)
		{
			bd = v;
			best = d;
		}
	}
	if (best < 0)
	{
		travel_stop();
		return (FALSE);
	}

	x = p_ptr->px + ddx_ddd[best];
	y = p_ptr->py + ddy_ddd[best];

	travel_disturbed = FALSE;

	/* Closed door in the way: open it first (we stay where we are) */
	if (area(x, y)->feat == FEAT_CLOSED)
	{
		Term_keypress('+');
		Term_keypress(dir_key(ddx_ddd[best], ddy_ddd[best]));
		travel_ex = p_ptr->px;
		travel_ey = p_ptr->py;
		travel_steps++;
		/* Opening counts as a step; if it fails we'll stop next time */
		if (travel_steps > 500) travel_stop();
		return (TRUE);
	}

	Term_keypress(';');
	Term_keypress(dir_key(ddx_ddd[best], ddy_ddd[best]));
	travel_ex = x;
	travel_ey = y;
	travel_steps++;
	return (TRUE);
}

static void handle_tap(int tx, int ty)
{
	int x, y, dx, dy;

	if (!character_dungeon || !p_ptr->cmd.inkey_flag) return;

	term_to_map(tx, ty, &x, &y);
	if (!map_ok(x, y)) return;

	dx = x - p_ptr->px;
	dy = y - p_ptr->py;
	if (!dx && !dy) return;

	/* Next to the player: plain move / attack */
	if (ABS(dx) <= 1 && ABS(dy) <= 1)
	{
		Term_keypress(';');
		Term_keypress(dir_key(dx, dy));
		return;
	}

	travel_x = x;
	travel_y = y;
	travel_steps = 0;
	travel_disturbed = FALSE;
	travel_on = TRUE;
	if (!travel_step()) java_text(1, "You can't find a way there.");
}

/* ------------------------------------------------------------------ */
/* Long-press: describe a square                                      */

static void handle_look(int tx, int ty)
{
	char buf[256];
	int x, y;
	cave_type *c_ptr;
	pcave_type *pc_ptr;

	if (!character_dungeon) return;
	term_to_map(tx, ty, &x, &y);
	if (!map_ok(x, y)) return;

	c_ptr = area(x, y);
	pc_ptr = parea(x, y);

	if (x == p_ptr->px && y == p_ptr->py)
	{
		strnfmt(buf, sizeof(buf), "You (%d/%d hit points).", p_ptr->chp, p_ptr->mhp);
		java_text(0, buf);
		return;
	}

	/* A monster the player can see */
	if (c_ptr->m_idx && m_list[c_ptr->m_idx].ml)
	{
		monster_type *m_ptr = &m_list[c_ptr->m_idx];
		strnfmt(buf, sizeof(buf), "%v (%s)", MONSTER_FMT(m_ptr, 0x08),
				look_mon_desc(c_ptr->m_idx));
		buf[0] = toupper((unsigned char)buf[0]);
		java_text(0, buf);
		return;
	}

	/* An object the player has seen */
	if (c_ptr->o_idx)
	{
		object_type *o_ptr = &o_list[c_ptr->o_idx];
		if (o_ptr->info & OB_SEEN)
		{
			strnfmt(buf, sizeof(buf), "%v", OBJECT_FMT(o_ptr, TRUE, 3));
			buf[0] = toupper((unsigned char)buf[0]);
			java_text(0, buf);
			return;
		}
	}

	/* What the player remembers of the terrain */
	if (pc_ptr->feat != FEAT_NONE)
	{
		strnfmt(buf, sizeof(buf), "%s", f_name + f_info[pc_ptr->feat].name);
		buf[0] = toupper((unsigned char)buf[0]);
		java_text(0, buf);
		return;
	}

	java_text(0, "You don't know what is there.");
}

/* ------------------------------------------------------------------ */
/* Term hooks                                                         */

static term main_term;

static errr process_events(bool wait)
{
	ev_t ev;
	static bool delay_checked = FALSE;

	/*
	 * Spell, breath and missile animations pause delay_factor^3 ms per step.
	 * Savefiles start with 0, which skips the animations entirely, so give
	 * every game a short delay once it is loaded (Options can change it).
	 */
	if (!delay_checked && character_generated)
	{
		if (!delay_factor) delay_factor = 3;
		delay_checked = TRUE;
	}

	while (TRUE)
	{
		/* Keep travelling when the game asks for the next command */
		if (travel_on && p_ptr->cmd.inkey_flag)
		{
			/* Let the UI see each step */
			if (travel_steps > 0) usleep(40000);

			/* A new tap or key cancels travel */
			pthread_mutex_lock(&q_mx);
			if (q_head != q_tail) travel_on = FALSE;
			pthread_mutex_unlock(&q_mx);

			if (travel_on && travel_step()) return (0);
		}

		if (!pop_event(&ev, wait)) return (0);

		switch (ev.type)
		{
			case EV_KEY:
				Term_keypress(ev.a);
				return (0);

			case EV_TAP:
				handle_tap(ev.a, ev.b);
				return (0);

			case EV_LOOK:
				handle_look(ev.a, ev.b);
				break;

			case EV_SAVE:
				/*
				 * Events are only read while the game waits for a key, so
				 * the game state is whole: safe to save in any menu once a
				 * character is playing.
				 */
				if (character_generated && character_dungeon)
				{
					/*
					 * Save quietly: do_cmd_save_game() prints messages that
					 * wait for a key at -more-, which would hang a
					 * background save when the app is closed.
					 */
					(void)strcpy(p_ptr->state.died_from, "(saved)");
					if (!save_player()) java_text(1, "Saving the game failed!");
					else LOG("saved to %s", savefile);
					(void)strcpy(p_ptr->state.died_from, "(alive and well)");
				}
				break;

			case EV_STOP:
				travel_stop();
				break;
		}

		/* Events that queued no key: keep waiting if asked to */
		if (Term->key_head != Term->key_tail) return (0);
	}
}

static errr xtra_hook(int n, int v)
{
	switch (n)
	{
		case TERM_XTRA_EVENT:
			return process_events(v ? TRUE : FALSE);

		case TERM_XTRA_FLUSH:
		{
			ev_t ev;
			/* Drop pending key presses (game asked to flush input) */
			while (pop_event(&ev, FALSE)) ;
			return (0);
		}

		case TERM_XTRA_FRESH:
			publish_frame();
			return (0);

		case TERM_XTRA_DELAY:
			if (v > 0)
			{
				publish_frame();
				usleep(v * 1000);
			}
			return (0);

		case TERM_XTRA_NOISE:
			java_text(2, "");
			return (0);

		case TERM_XTRA_SHAPE:
		case TERM_XTRA_FROSH:
		case TERM_XTRA_REACT:
		case TERM_XTRA_BORED:
		case TERM_XTRA_ALIVE:
		case TERM_XTRA_LEVEL:
			return (0);

		case TERM_XTRA_SOUND:
			java_sound(v);
			return (0);
	}
	return (1);
}

/* Drawing happens in Kotlin from the screen buffer, so these do nothing */
static errr curs_hook(int x, int y) { (void)x; (void)y; return (0); }
static errr wipe_hook(int x, int y, int n) { (void)x; (void)y; (void)n; return (0); }
static errr text_hook(int x, int y, int n, byte a, cptr s)
{ (void)x; (void)y; (void)n; (void)a; (void)s; return (0); }
static errr pict_hook(int x, int y, int n, const byte *ap, const char *cp,
					  const byte *tap, const char *tcp)
{ (void)x; (void)y; (void)n; (void)ap; (void)cp; (void)tap; (void)tcp; return (0); }

static void init_main_term(void)
{
	term *t = &main_term;

	term_init(t, TERM_W, TERM_H, 1024);
	t->soft_cursor = TRUE;
	t->higher_pict = TRUE;
	t->attr_blank = TERM_WHITE;
	t->char_blank = ' ';
	t->never_bored = TRUE;
	t->never_frosh = TRUE;

	t->xtra_hook = xtra_hook;
	t->curs_hook = curs_hook;
	t->wipe_hook = wipe_hook;
	t->text_hook = text_hook;
	t->pict_hook = pict_hook;

	Term_activate(t);
	angband_term[0] = t;
}

/* ------------------------------------------------------------------ */
/* Startup / shutdown                                                 */

static void hook_plog(cptr str)
{
	LOG("plog: %s", str);
	java_text(1, str);
}

static void hook_quit(cptr str)
{
	LOG("quit: %s", str ? str : "(null)");
	if (genv && game_cls)
	{
		jstring s = (*genv)->NewStringUTF(genv, str ? str : "");
		(*genv)->CallStaticVoidMethod(genv, game_cls, mid_on_quit, s);
	}
	/* Never exit() the app process from the game thread */
	pthread_exit(NULL);
}

static void hook_core(cptr str)
{
	LOG("core: %s", str ? str : "(null)");
	hook_quit(str);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeRun(JNIEnv *env, jclass cls, jstring jlib)
{
	char path[1024];
	const char *lib = (*env)->GetStringUTFChars(env, jlib, NULL);

	genv = env;
	game_cls = (*env)->NewGlobalRef(env, cls);
	mid_on_frame = (*env)->GetStaticMethodID(env, cls, "onFrame", "()V");
	mid_on_text = (*env)->GetStaticMethodID(env, cls, "onText", "(ILjava/lang/String;)V");
	mid_on_quit = (*env)->GetStaticMethodID(env, cls, "onQuit", "(Ljava/lang/String;)V");
	mid_on_sound = (*env)->GetStaticMethodID(env, cls, "onSound", "(I)V");

	plog_aux = hook_plog;
	quit_aux = hook_quit;
	core_aux = hook_core;

	/* lib path must end with a slash */
	strnfmt(path, sizeof(path), "%s/", lib);
	(*env)->ReleaseStringUTFChars(env, jlib, lib);
	init_file_paths(path);

	/* Keep the "user" folder inside the app, not ~/.angband */
	string_free(ANGBAND_DIR_USER);
	{
		char user[1024];
		path_make(user, ANGBAND_DIR, "user");
		ANGBAND_DIR_USER = string_make(user);
	}

	/* One fixed savefile */
	player_uid = 1000;
	strcpy(player_name, "PLAYER");
	process_player_name(TRUE);

	init_main_term();

	/* 32x32 tile mode: Crawl tiles */
	use_graphics = GRAPHICS_DAVID_GERVAIS;
	use_sound = TRUE;
	use_transparency = TRUE;
	ANGBAND_SYS = "and";

	init_angband();
	pause_line(23);
	play_game(FALSE);
	cleanup_angband();
	quit(NULL);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeKey(JNIEnv *env, jclass cls, jint key)
{
	(void)env; (void)cls;
	push_event(EV_KEY, key, 0);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeTap(JNIEnv *env, jclass cls, jint x, jint y)
{
	(void)env; (void)cls;
	push_event(EV_TAP, x, y);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeLook(JNIEnv *env, jclass cls, jint x, jint y)
{
	(void)env; (void)cls;
	push_event(EV_LOOK, x, y);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeSave(JNIEnv *env, jclass cls)
{
	(void)env; (void)cls;
	push_event(EV_SAVE, 0, 0);
}

JNIEXPORT void JNICALL
Java_com_zangtiles_Game_nativeStopTravel(JNIEnv *env, jclass cls)
{
	(void)env; (void)cls;
	push_event(EV_STOP, 0, 0);
}

/* Copy the latest frame; returns its version number */
JNIEXPORT jint JNICALL
Java_com_zangtiles_Game_nativeFrame(JNIEnv *env, jclass cls, jbyteArray out, jintArray ctx)
{
	int v;
	(void)cls;
	pthread_mutex_lock(&f_mx);
	(*env)->SetByteArrayRegion(env, out, 0, sizeof(frame), (const jbyte *)frame);
	(*env)->SetIntArrayRegion(env, ctx, 0, CTX_SIZE, frame_ctx);
	v = frame_version;
	pthread_mutex_unlock(&f_mx);
	return v;
}
