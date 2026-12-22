#include "game.h"
#include <string.h>
#include <stdio.h>
#include <limits.h>

#define MAGIC 0x53545031u
static bool say(Game *g,const char *text){snprintf(g->message,sizeof(g->message),"%s",text);return false;}
static int units(const uint16_t m[3]){return m[0]+m[1]+m[2];}
const MapDef *game_map(const Game *g){return g->active>=1 && g->active<=4?&game_maps[g->active-1]:NULL;}
char game_tile(const Game *g,int x,int y){const MapDef *m=game_map(g);return m && x>=0 && x<9 && y>=0 && y<7?m->rows[y][x]:'#';}
int game_capacity(const Game *g){return g->locked_equipment==1?4:3;}
bool game_passable(const Game *g,int x,int y){char t=game_tile(g,x,y);return t!='#' && (t!='M'||(g->milestones&2)) && (t!='D'||g->locked_equipment==2);}
void game_new(Game *g){memset(g,0,sizeof(*g));g->magic=MAGIC;g->version=GAME_VERSION;g->scene=INTRO;g->focus_goal=1500;g->highlight=255;say(g,"失联的信号：用专注为旅程准备时间。");}
bool game_valid(const Game *g){
    if(g->magic!=MAGIC||g->version!=GAME_VERSION||g->scene>HELP||g->stage>REPAIRED||g->active>4||g->completed>15||g->milestones>15) return false;
    if(g->equipped>2||g->locked_equipment>2||g->owned>7||g->focus_phase>3||g->focus_seconds>1500||g->focus_goal!=1500) return false;
    if(g->active && (g->x>=9||g->y>=7||g->collections>2||units(g->cargo)>game_capacity(g))) return false;
    if((g->stage==NO_RUN)!=(g->active==0)||g->allocated>1200) return false;
    if((uint64_t)g->reserve+g->allocated+g->consumed!=g->total_credit)return false;
    for(int i=0;i<6;i++)if(g->wires[i]>3)return false;
    return true;
}
static void allocate(Game *g){if(g->stage!=PREPARING)return;uint32_t n=1200-g->allocated;if(n>g->reserve)n=g->reserve;g->reserve-=n;g->allocated+=n;if(g->allocated==1200)g->stage=READY;}
static int connections(int v){return (1<<v)|(1<<((v+1)%4));}
unsigned game_powered(const Game *g){
    const MapDef *m=game_map(g);if(!m||!g->wiring_started)return 0;
    if(!(connections(g->wires[m->wire_input])&8))return 0;
    unsigned powered=1u<<m->wire_input;
    static const int dx[]={0,1,0,-1},dy[]={-1,0,1,0};
    for(int k=0;k<6;k++)for(int i=0;i<6;i++)if(powered&(1u<<i))for(int d=0;d<4;d++){
        int x=i%3+dx[d],y=i/3+dy[d],j=y*3+x;
        if(x>=0&&x<3&&y>=0&&y<2&&(connections(g->wires[i])&(1<<d))&&(connections(g->wires[j])&(1<<((d+2)%4))))powered|=1u<<j;
    }
    return powered;
}
bool game_connected(const Game *g){const MapDef *m=game_map(g);return m&&(game_powered(g)&(1u<<m->wire_output))&&(connections(g->wires[m->wire_output])&2);}
int game_signal(const Game *g){
    if(g->active!=4||!(g->milestones&4))return -1;
    int dist[63],q[63],head=0,tail=0;for(int i=0;i<63;i++)dist[i]=-1;
    int start=g->y*9+g->x;q[tail++]=start;dist[start]=0;
    static const int dx[]={0,1,0,-1},dy[]={-1,0,1,0};
    while(head<tail){int p=q[head++];if(game_tile(g,p%9,p/9)=='G')return dist[p];
        for(int d=0;d<4;d++){int x=p%9+dx[d],y=p/9+dy[d],n=y*9+x;if(x>=0&&x<9&&y>=0&&y<7&&dist[n]<0&&game_passable(g,x,y)){dist[n]=dist[p]+1;q[tail++]=n;}}}
    return -1;
}
bool game_apply(Game *g,Action a,int arg){
    if(g->focus_phase && a!=ACT_FAST_FORWARD && a!=ACT_SETTLE && a!=ACT_PAUSE_FOCUS && a!=ACT_FINISH_FOCUS && a!=ACT_TICK)
        return say(g,"先结束专注并确认结算，再继续探索。");
    const MapDef *m=game_map(g);
    switch(a){
    case ACT_BASE: g->scene=BASE; say(g,"先选择远征，再开始专注。现场会自动保存。");break;
    case ACT_SELECT_MENU: g->scene=SELECT;break;
    case ACT_SELECT:
        if(g->active)return say(g,"已有远征，请继续现场或取消尚未出发的准备。");
        if(arg<1||arg>4||(g->completed&(1<<(arg-1)))||(arg>1&&!(g->completed&(1<<(arg-2)))))return say(g,"请先完成上一段远征并返回基地。");
        g->active=arg;g->stage=PREPARING;g->x=1;g->y=1;g->facing=1;g->claimed=0;g->collections=2;g->wiring_started=0;g->highlight=255;
        memset(g->cargo,0,sizeof(g->cargo));g->allocated=0;allocate(g);g->scene=BASE;say(g,game_map(g)->story);break;
    case ACT_ENTER:
        if(g->stage==READY){g->stage=FIELD;g->locked_equipment=g->equipped;g->scene=MAP;say(g,"点击相邻道路移动，或使用屏幕方向键。G是目标，S是返航点。");}
        else if(g->stage==FIELD||g->stage==REPAIRED){g->scene=MAP;say(g,"继续已保存的现场，货仓、接线和回收次数保持不变。");}
        else return say(g,"远征需要20分钟准备。先完成专注，再确认结算。");
        break;
    case ACT_START_FOCUS:
        g->focus_phase=1;g->focus_seconds=0;g->scene=FOCUS;say(g,"自由专注已开始。这里是独立演示档案，可使用演示快进。");break;
    case ACT_FAST_FORWARD:
        if(g->focus_phase!=1)return say(g,"请先开始或继续专注。");
        g->focus_seconds=1500;g->focus_phase=3;g->scene=RESULT;say(g,"演示25分钟已结束，确认结算后开放探索。");break;
    case ACT_PAUSE_FOCUS:
        if(g->focus_phase==3)return say(g,"请先确认结算。");
        g->focus_phase=g->focus_phase==1?2:1;say(g,g->focus_phase==2?"专注已暂停，暂停期间不开放游戏。":"继续专注。");break;
    case ACT_FINISH_FOCUS:
        if(g->focus_phase==1||g->focus_phase==2){g->focus_phase=3;g->scene=RESULT;say(g,"本次专注已结束，确认结算后返回基地。");}else return false;break;
    case ACT_SETTLE:
        if(g->focus_phase!=3)return say(g,"没有等待结算的专注。");
        if(UINT32_MAX-g->total_credit<g->focus_seconds)return say(g,"时间计数已达上限。");
        g->total_credit+=g->focus_seconds;g->reserve+=g->focus_seconds;allocate(g);g->focus_phase=0;g->focus_seconds=0;g->scene=BASE;
        say(g,"专注已结算。远征准备最多使用20分钟，多余时间保留在储备。");break;
    case ACT_TICK:
        if(g->focus_phase!=1||arg<=0)return false;
        if((unsigned)arg>=1500-g->focus_seconds){g->focus_seconds=1500;g->focus_phase=3;g->scene=RESULT;say(g,"专注完成，请确认结算。");}else g->focus_seconds+=arg;
        break;
    case ACT_MOVE:{
        if(g->scene!=MAP||g->stage<FIELD)return false;
        static const int dx[]={0,1,0,-1},dy[]={-1,0,1,0};if(arg<0||arg>3)return false;
        int x=g->x+dx[arg],y=g->y+dy[arg];g->facing=arg;
        if(!game_passable(g,x,y))return say(g,game_tile(g,x,y)=='M'?"泥地需要防滑履带，先去河岸G安装组件。":game_tile(g,x,y)=='D'?"暗区需要探照灯。这是可选路线，不影响主线。":"前方是障碍，请换一条路。");
        g->x=x;g->y=y;char t=game_tile(g,x,y);g->scene=strchr("SGABCD",t)?INSPECT:MAP;
        say(g,g->scene==INSPECT?"已到达检查点，可以检查或关闭后继续走。":"继续探索。");break;}
    case ACT_INSPECT:
        if(m&&strchr("SGABCD",game_tile(g,g->x,g->y))){g->scene=INSPECT;break;}return say(g,"走到箱子、目标G或基地S后可以检查。");
    case ACT_CLOSE:g->scene=g->active&&g->stage>=FIELD?MAP:BASE;break;
    case ACT_COLLECT:{
        int site=game_tile(g,g->x,g->y)-'A';
        if(g->scene!=INSPECT||!m||site<0||site>3)return false;
        if(g->claimed&(1<<site))return say(g,"这里已回收完毕，重新进入不会刷新物资。");
        if(!g->collections)return say(g,"本次两次回收机会已用完，可以继续完成主线。");
        int n=m->loot[site][0]+m->loot[site][1]+m->loot[site][2];
        if(units(g->cargo)+n>game_capacity(g))return say(g,"货仓放不下整包物资，没有扣除回收次数。");
        for(int i=0;i<3;i++)g->cargo[i]+=m->loot[site][i];
        g->claimed|=1<<site;g->collections--;if(site==3&&g->active>=2)g->archives|=1<<(g->active-2);
        say(g,"整包物资已装入货仓，完成远征并回到S后入库。");break;}
    case ACT_WIRING:
        if(!m||game_tile(g,g->x,g->y)!='G'||g->stage<FIELD)return false;
        if(!g->wiring_started){memcpy(g->wires,m->wire_initial,6);g->wiring_started=1;}
        g->scene=WIRING;say(g,g->stage==REPAIRED?"电路已接通，返回S完成远征。":"点击带铜色边框的零件，顺时针旋转90度。连接左侧输入与右侧输出。");break;
    case ACT_ROTATE:
        if(g->scene!=WIRING||!m||!g->wiring_started||g->stage==REPAIRED)return false;
        if(arg<0||arg>=6||!(m->wire_mask&(1<<arg)))return say(g,"这个接口固定，请旋转铜色边框的零件。");
        g->wires[arg]=(g->wires[arg]+1)%4;g->highlight=255;
        if(game_connected(g)){g->stage=REPAIRED;g->milestones|=1<<(g->active-1);say(g,m->completion);}else say(g,"零件已旋转，绿色导线表示已经通电。");break;
    case ACT_HINT:
        if(!m||!g->wiring_started)return false;
        g->highlight=255;for(int i=0;i<6;i++)if((m->wire_mask&(1<<i))&&g->wires[i]!=m->wire_solution[i]){g->highlight=i;break;}
        say(g,g->stage==REPAIRED?"已经接通，回到S完成返航。":"已高亮一个需要旋转的零件，提示不会自动解题。");break;
    case ACT_RETURN:
        if(g->active&&g->stage==REPAIRED&&game_tile(g,g->x,g->y)=='S'){
            int id=g->active;g->completed|=1<<(id-1);g->history_claimed[id-1]=g->claimed;
            for(int i=0;i<3;i++){g->inventory[i]+=g->cargo[i];g->cargo[i]=0;}
            g->consumed+=g->allocated;g->allocated=0;g->active=0;g->stage=NO_RUN;g->wiring_started=0;
            g->scene=id==4?ENDING:BASE;say(g,id==4?game_ending:"远征已完成，货仓物资入库，下一段旅程已解锁。");
        }else {g->scene=BASE;say(g,"现场已保存。修复后需要亲自回到S才能完成远征，物资暂留货仓。");}break;
    case ACT_CANCEL:
        if(g->stage!=PREPARING&&g->stage!=READY)return say(g,"已进入现场，不能退款或重置回收。");
        g->reserve+=g->allocated;g->allocated=0;g->active=0;g->stage=NO_RUN;g->scene=BASE;say(g,"准备已取消，时间已退回储备。");break;
    case ACT_WORKSHOP:g->scene=WORKSHOP;break;
    case ACT_CRAFT:{
        if(g->stage>=FIELD)return say(g,"当前远征的装备已锁定，请完成返航后改造。");
        static const uint16_t cost[3][3]={{2,0,0},{0,1,1},{1,1,0}};
        if(arg<1||arg>3)return false;
        if(g->owned&(1<<(arg-1)))return say(g,"已经拥有，无需重复制作。");
        for(int i=0;i<3;i++)if(g->inventory[i]<cost[arg-1][i])return say(g,"基地物资不足，先探索并返航入库。");
        for(int i=0;i<3;i++){g->inventory[i]-=cost[arg-1][i];}
        g->owned|=1<<(arg-1);say(g,"制作完成！货架和探照灯需要再点击装备。");break;}
    case ACT_EQUIP:
        if(g->stage>=FIELD)return say(g,"本次装备已锁定，暂停或回基地不会改变现场装备。");
        if(arg<0||arg>2||(arg&&!(g->owned&(1<<(arg-1)))))return say(g,"需要先制作这件装备。");
        g->equipped=arg;say(g,"装备已切换。货架与探照灯共用一个可选槽。");break;
    case ACT_ARCHIVE:g->scene=ARCHIVE;break;
    case ACT_HELP:g->scene=HELP;break;
    default:return false;
    }
    ++g->revision;return true;
}

/* Runs against isolated RAM states; never changes the user's saved game. */
int game_selftest(void){
    int failures=0;
    #define CHECK(x) do {if(!(x)){printf("SELFTEST FAIL line %d: %s\n",__LINE__,#x);failures++;}}while(0)
    Game g;game_new(&g);CHECK(game_valid(&g));game_apply(&g,ACT_BASE,0);
    CHECK(!game_apply(&g,ACT_SELECT,2));CHECK(game_apply(&g,ACT_SELECT,1));
    CHECK(!game_apply(&g,ACT_ENTER,0));game_apply(&g,ACT_START_FOCUS,0);CHECK(!game_apply(&g,ACT_ENTER,0));
    game_apply(&g,ACT_FAST_FORWARD,0);game_apply(&g,ACT_SETTLE,0);
    CHECK(g.allocated==1200&&g.reserve==300&&g.total_credit==1500);CHECK(!game_apply(&g,ACT_SETTLE,0));
    CHECK(game_apply(&g,ACT_CANCEL,0));CHECK(g.reserve==1500&&g.allocated==0);
    for(int id=1;id<=4;id++){
        CHECK(game_apply(&g,ACT_SELECT,id));
        if(g.stage!=READY){game_apply(&g,ACT_START_FOCUS,0);game_apply(&g,ACT_FAST_FORWARD,0);game_apply(&g,ACT_SETTLE,0);}
        CHECK(game_apply(&g,ACT_ENTER,0));CHECK(!game_apply(&g,ACT_CANCEL,0));
        int gx=0,gy=0;for(int y=0;y<7;y++)for(int x=0;x<9;x++)if(game_tile(&g,x,y)=='G'){gx=x;gy=y;}
        /* Verify original map has a passable route with current milestones. */
        int seen[63]={0},q[63],h=0,t=0;q[t++]=10;seen[10]=1;
        while(h<t){int p=q[h++];int dx[4]={0,1,0,-1},dy[4]={-1,0,1,0};for(int d=0;d<4;d++){int x=p%9+dx[d],y=p/9+dy[d],n=y*9+x;if(x>=0&&x<9&&y>=0&&y<7&&!seen[n]&&game_passable(&g,x,y)){seen[n]=1;q[t++]=n;}}}
        CHECK(seen[gy*9+gx]);g.x=gx;g.y=gy;g.scene=INSPECT;CHECK(game_apply(&g,ACT_WIRING,0));CHECK(!game_connected(&g));
        const MapDef *m=game_map(&g);for(int i=0;i<6;i++)while(g.wires[i]!=m->wire_solution[i])game_apply(&g,ACT_ROTATE,i);
        CHECK(game_connected(&g));CHECK(g.stage==REPAIRED);CHECK(!(g.completed&(1<<(id-1))));
        game_apply(&g,ACT_RETURN,0);CHECK(g.active==id);g.x=1;g.y=1;CHECK(game_apply(&g,ACT_RETURN,0));CHECK(g.completed&(1<<(id-1)));CHECK(game_valid(&g));
    }
    CHECK(g.completed==15&&g.consumed==4800&&g.total_credit==6000&&g.reserve==1200);
    game_new(&g);game_apply(&g,ACT_BASE,0);game_apply(&g,ACT_SELECT,1);game_apply(&g,ACT_START_FOCUS,0);game_apply(&g,ACT_FAST_FORWARD,0);game_apply(&g,ACT_SETTLE,0);game_apply(&g,ACT_ENTER,0);
    g.x=7;g.y=1;g.scene=INSPECT;CHECK(game_apply(&g,ACT_COLLECT,0));CHECK(g.cargo[0]==2);CHECK(!game_apply(&g,ACT_COLLECT,0));CHECK(g.collections==1);
    g.x=1;g.y=3;CHECK(game_apply(&g,ACT_COLLECT,0));CHECK(g.cargo[1]==1&&g.collections==0);
    g.x=4;g.y=5;CHECK(!game_apply(&g,ACT_COLLECT,0));CHECK(g.cargo[2]==0);CHECK(!game_apply(&g,ACT_CRAFT,1));
    CHECK(game_valid(&g));
    printf("SELFTEST %s: focus accounting, 4 maps, circuits, return, cargo, equipment\n",failures?"FAILED":"PASSED");return failures;
}
