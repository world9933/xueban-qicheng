#pragma once
#include <stdbool.h>
#include <stdint.h>
#define GAME_VERSION 1
typedef enum { INTRO, BASE, SELECT, FOCUS, RESULT, MAP, INSPECT, WIRING, WORKSHOP, ARCHIVE, ENDING, HELP } Scene;
typedef enum { NO_RUN, PREPARING, READY, FIELD, REPAIRED } RunStage;
typedef enum { ACT_BASE, ACT_SELECT, ACT_ENTER, ACT_START_FOCUS, ACT_FAST_FORWARD, ACT_SETTLE,
    ACT_PAUSE_FOCUS, ACT_FINISH_FOCUS, ACT_MOVE, ACT_INSPECT, ACT_CLOSE, ACT_COLLECT,
    ACT_WIRING, ACT_ROTATE, ACT_HINT, ACT_RETURN, ACT_CANCEL, ACT_WORKSHOP, ACT_CRAFT,
    ACT_EQUIP, ACT_ARCHIVE, ACT_HELP, ACT_SELECT_MENU, ACT_TICK } Action;
typedef struct {
    const char *name,*part,*story,*completion;
    const char *rows[7];
    uint8_t loot[4][3],wire_solution[6],wire_initial[6],wire_mask,wire_input,wire_output;
} MapDef;
extern const MapDef game_maps[4];
extern const char *game_archives[3],*game_ending;
typedef struct {
    uint32_t magic,version,revision;
    uint32_t reserve,allocated,total_credit,consumed;
    uint32_t focus_seconds,focus_goal;
    uint8_t scene,stage,active,completed,milestones;
    uint8_t owned,equipped,locked_equipment;
    uint8_t x,y,facing,claimed,collections;
    uint8_t wiring_started,wires[6],highlight;
    uint8_t focus_phase,archives,history_claimed[4];
    uint16_t inventory[3],cargo[3];
    char message[360];
} Game;
void game_new(Game *g);
bool game_apply(Game *g,Action action,int arg);
bool game_valid(const Game *g);
const MapDef *game_map(const Game *g);
char game_tile(const Game *g,int x,int y);
bool game_passable(const Game *g,int x,int y);
int game_capacity(const Game *g);
unsigned game_powered(const Game *g);
bool game_connected(const Game *g);
int game_signal(const Game *g);
int game_selftest(void);
