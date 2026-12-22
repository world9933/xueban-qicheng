#include "focus_sync.h"
#include "focus_archive.h"
#include "focus_completion.h"
#include "focus_runtime.h"
#include "esp_timer.h"
#include "mbedtls/sha256.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>

static cJSON *staged, *current, *pending;
static char request_message_id[81];
static uint32_t acked, served;
typedef struct { uint32_t through, first, pending; } ack_record_t;
static struct { uint32_t count; ack_record_t items[16]; } ack_history;
static cJSON *ack_result(const ack_record_t *a) {
    cJSON *r=cJSON_CreateObject();cJSON_AddNumberToObject(r,"throughSeq",a->through);cJSON_AddNumberToObject(r,"firstAvailableEventSeq",a->first);cJSON_AddNumberToObject(r,"pendingCount",a->pending);return r;
}
static focus_storage_t *store;
static esp_err_t reserve_external_write(size_t bytes) {
    focus_storage_capacity_t capacity;
    return focus_storage_preflight_external_blob_write(store,bytes,&capacity);
}
static const cJSON *get(const cJSON *o,const char *k) { return cJSON_GetObjectItemCaseSensitive(o,k); }
static const char *str(const cJSON *o,const char *k) { const cJSON *v=get(o,k); return cJSON_IsString(v)?v->valuestring:""; }
static bool integer(const cJSON *o,const char *k,int64_t lo,int64_t hi,int64_t *out) {
    const cJSON *v=get(o,k); if(!cJSON_IsNumber(v)||!isfinite(v->valuedouble)||v->valuedouble<lo||v->valuedouble>hi||floor(v->valuedouble)!=v->valuedouble)return false;
    *out=(int64_t)v->valuedouble;return true;
}
static int64_t number(const cJSON *o,const char *k) { const cJSON *v=get(o,k);return cJSON_IsNumber(v)?(int64_t)v->valuedouble:0; }
static uint32_t last_seq(void) { uint32_t last=store->state.next_event_seq?store->state.next_event_seq-1:0; for(uint32_t i=0;i<store->event_count;i++)if(store->events[i].event_seq>last)last=store->events[i].event_seq;for(uint32_t i=0;i<store->v3_record_count;i++)if(store->v3_records[i].event_seq>last)last=store->v3_records[i].event_seq;return last; }
static uint32_t first_seq(void) {
    for(uint32_t i=0;i<store->event_count;i++)if(store->events[i].event_seq>acked)return store->events[i].event_seq;
    return last_seq()+1;
}
void focus_sync_hash(const void *data,size_t n,char out[65]) { uint8_t h[32];mbedtls_sha256(data,n,h,0);for(int i=0;i<32;i++)snprintf(out+i*2,3,"%02x",h[i]); }
static esp_err_t save_json(const char *key,const cJSON *value) {
    char *json=cJSON_PrintUnformatted(value);if(!json)return ESP_ERR_NO_MEM;
    size_t bytes=strlen(json)+1;focus_storage_capacity_t capacity;
    esp_err_t e=focus_storage_preflight_external_blob_write(store,bytes,&capacity);
    if(e==ESP_OK)e=nvs_set_blob(store->handle,key,json,bytes);
    free(json);
    return e==ESP_OK?nvs_commit(store->handle):e;
}
static esp_err_t load_json(const char *key,cJSON **out) {
    size_t n=0;esp_err_t e=nvs_get_blob(store->handle,key,NULL,&n);if(e==ESP_ERR_NVS_NOT_FOUND){*out=NULL;return ESP_OK;}
    if(e!=ESP_OK) { return e; }
    if(n>40000||!n)return ESP_ERR_INVALID_SIZE;
    char *data=malloc(n);if(!data)return ESP_ERR_NO_MEM;e=nvs_get_blob(store->handle,key,data,&n);
    if(e==ESP_OK){*out=cJSON_ParseWithLength(data,n);if(!*out)e=ESP_ERR_INVALID_STATE;}free(data);return e;
}
static esp_err_t save_cursor(const char *key,uint32_t seq) { esp_err_t e=reserve_external_write(sizeof(seq));if(e==ESP_OK)e=nvs_set_u32(store->handle,key,seq);return e==ESP_OK?nvs_commit(store->handle):e; }
static esp_err_t use_queue(const cJSON *bundle) {
    char *json=cJSON_PrintUnformatted(get(bundle,"items"));if(!json)return ESP_ERR_NO_MEM;
    esp_err_t e=focus_storage_set_queue_json(store,json);free(json);if(e!=ESP_OK)return e;
    return focus_runtime_reload_queue();
}
esp_err_t focus_sync_init(void) {
    store=focus_runtime_storage();esp_err_t e=load_json("qbundle",&current);if(e!=ESP_OK)return e;
    e=load_json("qpending",&pending);if(e!=ESP_OK)return e;e=load_json("qstage",&staged);if(e!=ESP_OK)return e;
    e=focus_completion_reconcile_authoritative_queue(current!=NULL,current?number(current,"taskRevision"):0);if(e!=ESP_OK)return e;
    focus_completion_connection_reset();
    e=nvs_get_u32(store->handle,"acked",&acked);if(e!=ESP_OK&&e!=ESP_ERR_NVS_NOT_FOUND)return e;
    e=nvs_get_u32(store->handle,"served",&served);if(e!=ESP_OK&&e!=ESP_ERR_NVS_NOT_FOUND)return e;
    size_t history_size=sizeof(ack_history);e=nvs_get_blob(store->handle,"ack_history",&ack_history,&history_size);
    if(e==ESP_OK){if(history_size!=sizeof(ack_history)||ack_history.count>16)return ESP_ERR_INVALID_STATE;for(uint32_t i=0;i<ack_history.count;i++)if(ack_history.items[i].through>served||(i&&ack_history.items[i].through<=ack_history.items[i-1].through))return ESP_ERR_INVALID_STATE;if(ack_history.count)acked=ack_history.items[ack_history.count-1].through;}
    else if(e!=ESP_ERR_NVS_NOT_FOUND)return e;
    if(acked){e=focus_storage_ack(store,acked);if(e!=ESP_OK)return e;focus_runtime_refresh_events();}
    e=focus_archive_init(store);if(e!=ESP_OK)return e;
    /* Storage loaded qbundle before session recovery. Do not reset the restored selection here. */
    return ESP_OK;
}
bool focus_sync_tick(void) {
    bool changed=false;
    bool ready=focus_runtime_can_apply_queue();
    if(focus_archive_poll(ready)){focus_runtime_refresh_events();changed=true;}
    if(!pending||!ready)return changed;
    int64_t revision=number(pending,"taskRevision");
    if(focus_completion_prepare_authoritative_queue(revision)!=ESP_OK)return changed;
    if(save_json("qbundle",pending)!=ESP_OK)return changed;
    /* Reload can update the selected task or latch a visible storage error
     * before returning failure, so conservatively dirty the UI first. */
    changed=true;
    if(use_queue(pending)!=ESP_OK)return changed;
    if(focus_completion_commit_authoritative_queue(revision)!=ESP_OK)return changed;
    cJSON_Delete(current);current=pending;pending=NULL;
    /* A stale pending key is harmless: startup replays the same revision. */
    nvs_erase_key(store->handle,"qpending");nvs_commit(store->handle);
    return changed;
}
void focus_sync_connection_reset(void) { focus_completion_connection_reset(); }
void focus_sync_set_request_context(const char *message_id) { snprintf(request_message_id,sizeof(request_message_id),"%s",message_id?message_id:""); }
static cJSON *session_state(void) {
    const focus_runtime_state_t *s=focus_runtime_state();cJSON *p=cJSON_CreateObject();
    cJSON_AddStringToObject(p,"state",focus_ui_state_name(s->ui_state));cJSON_AddStringToObject(p,"mode",focus_mode_name(s->mode));
    cJSON_AddStringToObject(p,"phase",focus_phase_name(s->phase));
    cJSON_AddNumberToObject(p,"plannedSeconds",s->planned_seconds);cJSON_AddNumberToObject(p,"effectiveSeconds",s->effective_seconds);cJSON_AddNumberToObject(p,"remainingSeconds",s->remaining_seconds);cJSON_AddBoolToObject(p,"relayOn",s->relay_on);
    if(s->selected_task>=0&&s->selected_task<s->task_count){const focus_task_t *t=&s->tasks[s->selected_task];cJSON *task=cJSON_AddObjectToObject(p,"task");cJSON_AddStringToObject(task,"occurrenceId",t->occurrence_id);cJSON_AddStringToObject(task,"taskId",t->task_id);cJSON_AddStringToObject(task,"title",t->title);cJSON_AddStringToObject(task,"listName",t->list_name);cJSON_AddNumberToObject(task,"plannedMinutes",t->planned_minutes);}
    return p;
}
static cJSON *hello(void) {
    cJSON *p=cJSON_CreateObject();cJSON_AddNumberToObject(p,"protocolMajor",1);cJSON_AddNumberToObject(p,"protocolMinor",1);cJSON_AddStringToObject(p,"firmwareVersion","studypal-focus-v1");cJSON_AddNumberToObject(p,"rulesVersion",6);cJSON_AddNumberToObject(p,"contentVersion",1);cJSON_AddNumberToObject(p,"assetVersion",1);cJSON_AddStringToObject(p,"deviceId",store->device_id);cJSON_AddStringToObject(p,"worldId",store->world_id);cJSON_AddNumberToObject(p,"worldEpoch",store->epoch);cJSON_AddNumberToObject(p,"worldRevision",last_seq());cJSON_AddNumberToObject(p,"lastEventSeq",last_seq());cJSON_AddNumberToObject(p,"firstAvailableEventSeq",first_seq());cJSON_AddNumberToObject(p,"controllerHighWater",0);cJSON_AddStringToObject(p,"worldMode","FOCUS_V1");
    cJSON *c=cJSON_AddObjectToObject(p,"capabilities");cJSON_AddBoolToObject(c,"timer",true);cJSON_AddBoolToObject(c,"screen",true);cJSON_AddBoolToObject(c,"transactionalTaskQueue",true);cJSON_AddBoolToObject(c,"taskCompletionRequests",true);cJSON_AddBoolToObject(c,"focusAccessory",true);cJSON_AddBoolToObject(c,"worldEngine",false);cJSON_AddBoolToObject(c,"expedition",false);cJSON_AddBoolToObject(c,"lockControl",false);cJSON_AddNumberToObject(c,"maxTaskItems",50);cJSON_AddNumberToObject(c,"displayWidth",800);cJSON_AddNumberToObject(c,"displayHeight",480);cJSON_AddItemToObject(p,"currentSession",session_state());return p;
}
static size_t codepoints(const char *s) { size_t n=0;for(;*s;s++)if(((unsigned char)*s&0xc0)!=0x80)n++;return n; }
static bool id(const char *s) { size_t n=strlen(s);if(!n||n>79)return false;for(;*s;s++)if(!((*s>='a'&&*s<='z')||(*s>='A'&&*s<='Z')||(*s>='0'&&*s<='9')||*s=='-'||*s=='_'||*s==':'||*s=='.'))return false;return true; }
static bool valid_task(const cJSON *t) {
    int64_t n;size_t title=codepoints(str(t,"title")),list=codepoints(str(t,"listName"));
    if(!cJSON_IsObject(t)||!id(str(t,"occurrenceId"))||!id(str(t,"nodeId"))||title<1||title>120||list<1||list>30||!cJSON_IsString(get(t,"ancestorPath"))||!cJSON_IsBool(get(t,"completed")))return false;
    if(!integer(t,"taskRevision",0,9007199254740991LL,&n)||!integer(t,"completionVersion",0,9007199254740991LL,&n)||!integer(t,"plannedMinutes",1,120,&n)||!integer(t,"priority",-2147483648LL,2147483647LL,&n))return false;
    const char *optional[]={"projectId","companionId","voyageGoalId",NULL};for(int i=0;optional[i];i++){const cJSON *v=get(t,optional[i]);if(v&&!cJSON_IsNull(v)&&(!cJSON_IsString(v)||!id(v->valuestring)))return false;}
    return true;
}
static cJSON *commit_result(const cJSON *bundle,bool deferred) { cJSON *p=cJSON_CreateObject();cJSON_AddNumberToObject(p,"taskRevision",number(bundle,"taskRevision"));cJSON_AddNumberToObject(p,"itemCount",cJSON_GetArraySize(get(bundle,"items")));cJSON_AddStringToObject(p,"sha256",str(bundle,"sha256"));cJSON_AddBoolToObject(p,"applied",!deferred);cJSON_AddBoolToObject(p,"deferred",deferred);return p; }

static cJSON *completion_request_json(const focus_completion_request_t *request) {
    cJSON *item=cJSON_CreateObject();if(!item)return NULL;
    cJSON_AddNumberToObject(item,"schemaVersion",request->schema_version);
    cJSON_AddStringToObject(item,"eventId",request->event_id);
    cJSON_AddStringToObject(item,"deviceId",request->device_id);
    cJSON_AddStringToObject(item,"worldId",request->world_id);
    cJSON_AddNumberToObject(item,"worldEpoch",request->world_epoch);
    cJSON_AddStringToObject(item,"taskId",request->task_id);
    cJSON_AddStringToObject(item,"occurrenceId",request->occurrence_id);
    cJSON_AddNumberToObject(item,"taskRevision",(double)request->task_revision);
    cJSON_AddNumberToObject(item,"completionVersion",(double)request->completion_version);
    if(request->clock_synced)cJSON_AddNumberToObject(item,"createdAtUtc",(double)request->created_at_utc_millis);else cJSON_AddNullToObject(item,"createdAtUtc");
    cJSON_AddStringToObject(item,"clockQuality",request->clock_synced?"SYNCED":"UNKNOWN");
    cJSON_AddStringToObject(item,"bootId",request->boot_id);
    return item;
}

static size_t completion_response_bytes(const cJSON *payload) {
    cJSON *response=cJSON_CreateObject();if(!response)return SIZE_MAX;
    cJSON *protocol=cJSON_AddObjectToObject(response,"protocol");
    cJSON_AddNumberToObject(protocol,"major",1);cJSON_AddNumberToObject(protocol,"minor",1);
    cJSON_AddStringToObject(response,"messageId",request_message_id);
    cJSON_AddStringToObject(response,"type","TASK_COMPLETIONS_PAGE");
    cJSON_AddStringToObject(response,"deviceId",store->device_id);
    cJSON_AddStringToObject(response,"worldId",store->world_id);
    cJSON_AddNumberToObject(response,"worldEpoch",store->epoch);
    cJSON *copy=cJSON_Duplicate(payload,true);
    if(!copy){cJSON_Delete(response);return SIZE_MAX;}
    cJSON_AddItemToObject(response,"payload",copy);
    char *encoded=cJSON_PrintUnformatted(response);cJSON_Delete(response);
    size_t bytes=encoded?strlen(encoded):SIZE_MAX;free(encoded);return bytes;
}

static cJSON *completion_page(int64_t max_items,int64_t max_bytes,const char **error) {
    const focus_completion_request_t *pending_items[FOCUS_COMPLETION_MAX_PENDING];
    size_t total=focus_completion_list_pending(pending_items,FOCUS_COMPLETION_MAX_PENDING);
    cJSON *result=cJSON_CreateObject(),*items=result?cJSON_AddArrayToObject(result,"items"):NULL;
    if(!result||!items){cJSON_Delete(result);return NULL;}
    size_t included=0;
    while(included<total&&included<(size_t)max_items){
        cJSON *item=completion_request_json(pending_items[included]);if(!item){cJSON_Delete(result);return NULL;}
        cJSON_AddItemToArray(items,item);
        cJSON *probe=cJSON_Duplicate(result,true);if(!probe){cJSON_Delete(result);return NULL;}
        cJSON_AddBoolToObject(probe,"more",included+1U<total);
        size_t bytes=completion_response_bytes(probe);cJSON_Delete(probe);
        if(!focus_completion_response_within_limit(bytes,(size_t)max_bytes)){
            cJSON_DeleteItemFromArray(items,cJSON_GetArraySize(items)-1);
            if(included==0U){cJSON_Delete(result);*error="MESSAGE_TOO_LARGE";return NULL;}
            break;
        }
        ++included;
    }
    cJSON_AddBoolToObject(result,"more",included<total);
    if(!focus_completion_response_within_limit(completion_response_bytes(result),(size_t)max_bytes)){cJSON_Delete(result);*error="MESSAGE_TOO_LARGE";return NULL;}
    for(size_t index=0;index<included;++index){
        if(!focus_completion_mark_served(pending_items[index]->event_id)){cJSON_Delete(result);*error="INVALID_TASK_COMPLETION_REQUEST";return NULL;}
    }
    return result;
}

cJSON *focus_sync_dispatch(const char *type,const cJSON *p,const char **response_type,const char **error) {
    *error=NULL;
    if(!strcmp(type,"HELLO")){*response_type="HELLO_RESULT";return hello();}
    if(!strcmp(type,"SET_CLIENT_CAPABILITIES")){
        const cJSON *value=get(p,"taskCompletionRequests");if(!cJSON_IsObject(p)||cJSON_GetArraySize(p)!=1||!cJSON_IsTrue(value)){*error="INVALID_CLIENT_CAPABILITIES";return NULL;}
        focus_completion_set_client_capability(true);
        cJSON *r=cJSON_CreateObject();cJSON_AddBoolToObject(r,"taskCompletionRequests",true);*response_type="CLIENT_CAPABILITIES_RESULT";return r;
    }
    if(!strcmp(type,"GET_SESSION_STATE")){*response_type="SESSION_STATE";return session_state();}
    if(!strcmp(type,"TIME_SYNC")){
        int64_t utc;if(!integer(p,"utcMillis",1,9007199254740991LL,&utc)||strcmp(str(p,"timezone"),"Asia/Shanghai")){*error="INVALID_ENVELOPE";return NULL;}
        /* Store the anchor separately; elapsed time always stays monotonic. */
        int64_t anchor[2]={utc,esp_timer_get_time()};esp_err_t e=reserve_external_write(sizeof(anchor));if(e==ESP_OK)e=nvs_set_blob(store->handle,"clock",anchor,sizeof(anchor));if(e==ESP_OK)e=nvs_commit(store->handle);if(e!=ESP_OK){*error="STORAGE_FULL";return NULL;}
        focus_storage_time_sync(utc);cJSON *r=cJSON_Duplicate(p,true);cJSON_AddBoolToObject(r,"accepted",true);*response_type="TIME_SYNC_RESULT";return r;
    }
    if(!strcmp(type,"TASK_QUEUE_STAGE")){
        int64_t rev,index,count;const cJSON *items=get(p,"items");
        if(!integer(p,"taskRevision",0,9007199254740991LL,&rev)||!integer(p,"partIndex",0,49,&index)||!integer(p,"partCount",1,50,&count)||index>=count||!cJSON_IsArray(items)){*error="INVALID_TASK_STAGE";return NULL;}
        const cJSON *item; cJSON_ArrayForEach(item,items)if(!valid_task(item)){*error="INVALID_TASK_STAGE";return NULL;}
        int64_t current_rev=current?number(current,"taskRevision"):-1,pending_rev=pending?number(pending,"taskRevision"):-1;
        if(rev<current_rev||rev<pending_rev){*error="TASK_REVISION_CONFLICT";return NULL;}
        cJSON *next=NULL;
        if(!staged||number(staged,"taskRevision")!=rev){next=cJSON_CreateObject();cJSON_AddNumberToObject(next,"taskRevision",rev);cJSON_AddNumberToObject(next,"partCount",count);cJSON *parts=cJSON_AddArrayToObject(next,"parts");for(int i=0;i<count;i++)cJSON_AddItemToArray(parts,cJSON_CreateNull());}
        else {if(number(staged,"partCount")!=count){*error="INVALID_TASK_STAGE";return NULL;}next=cJSON_Duplicate(staged,true);}
        cJSON *parts=cJSON_GetObjectItemCaseSensitive(next,"parts");
        if(!cJSON_IsNull(cJSON_GetArrayItem(parts,index))&&!cJSON_Compare(cJSON_GetArrayItem(parts,index),items,true)){cJSON_Delete(next);*error="INVALID_TASK_STAGE";return NULL;}
        cJSON_ReplaceItemInArray(parts,index,cJSON_Duplicate(items,true));int total=0;const cJSON *part;cJSON_ArrayForEach(part,parts)if(cJSON_IsArray(part))total+=cJSON_GetArraySize(part);
        char *raw=cJSON_PrintUnformatted(parts);bool too_large=!raw||strlen(raw)>32768;free(raw);
        if(total>50||too_large){cJSON_Delete(next);*error="TASK_QUEUE_TOO_LARGE";return NULL;}
        if(save_json("qstage",next)!=ESP_OK){cJSON_Delete(next);*error="STORAGE_FULL";return NULL;}
        cJSON_Delete(staged);staged=next;cJSON *r=cJSON_CreateObject();cJSON_AddNumberToObject(r,"taskRevision",rev);cJSON_AddNumberToObject(r,"partIndex",index);cJSON_AddNumberToObject(r,"partCount",count);cJSON_AddNumberToObject(r,"stagedItemCount",total);*response_type="TASK_QUEUE_STAGE_RESULT";return r;
    }
    if(!strcmp(type,"TASK_QUEUE_COMMIT")){
        int64_t rev,parts,count;if(!integer(p,"taskRevision",0,9007199254740991LL,&rev)||!integer(p,"partCount",1,50,&parts)||!integer(p,"itemCount",0,50,&count)||strlen(str(p,"sha256"))!=64){*error="INVALID_TASK_STAGE";return NULL;}
        *response_type="TASK_QUEUE_COMMIT_RESULT";
        const cJSON *old=pending&&number(pending,"taskRevision")==rev?pending:(current&&number(current,"taskRevision")==rev?current:NULL);
        if(old){if(strcmp(str(old,"sha256"),str(p,"sha256"))||count!=cJSON_GetArraySize(get(old,"items"))||parts!=number(old,"partCount")){*error="TASK_REVISION_CONFLICT";return NULL;}return commit_result(old,old==pending);}
        if(!staged||rev!=number(staged,"taskRevision")||parts!=number(staged,"partCount")){*error="INVALID_TASK_STAGE";return NULL;}
        cJSON *items=cJSON_CreateArray();const cJSON *part;cJSON_ArrayForEach(part,get(staged,"parts")){if(!cJSON_IsArray(part)){cJSON_Delete(items);*error="INVALID_TASK_STAGE";return NULL;}const cJSON *item;cJSON_ArrayForEach(item,part)cJSON_AddItemToArray(items,cJSON_Duplicate(item,true));}
        if(count!=cJSON_GetArraySize(items)){cJSON_Delete(items);*error="INVALID_TASK_STAGE";return NULL;}
        char *json=cJSON_PrintUnformatted(items);char digest[65];if(!json||strlen(json)>32768){free(json);cJSON_Delete(items);*error="TASK_QUEUE_TOO_LARGE";return NULL;}focus_sync_hash(json,strlen(json),digest);free(json);
        if(strcmp(digest,str(p,"sha256"))){cJSON_Delete(items);*error="TASK_HASH_MISMATCH";return NULL;}
        cJSON *bundle=cJSON_Duplicate(p,true);cJSON_AddItemToObject(bundle,"items",items);bool deferred=!focus_runtime_can_apply_queue();
        if(!deferred&&focus_completion_prepare_authoritative_queue(rev)!=ESP_OK){cJSON_Delete(bundle);*error="STORAGE_FULL";return NULL;}
        if(save_json(deferred?"qpending":"qbundle",bundle)!=ESP_OK){cJSON_Delete(bundle);*error="STORAGE_FULL";return NULL;}
        if(deferred){cJSON_Delete(pending);pending=bundle;}else{
            if(use_queue(bundle)!=ESP_OK||focus_completion_commit_authoritative_queue(rev)!=ESP_OK){cJSON_Delete(bundle);*error="STORAGE_FULL";return NULL;}
            cJSON_Delete(current);current=bundle;cJSON_Delete(pending);pending=NULL;nvs_erase_key(store->handle,"qpending");nvs_commit(store->handle);
        }
        cJSON_Delete(staged);staged=NULL;nvs_erase_key(store->handle,"qstage");nvs_commit(store->handle);return commit_result(bundle,deferred);
    }
    if(!strcmp(type,"GET_EVENTS")){
        int64_t after,through,maxitems,maxbytes;if(!integer(p,"afterSeq",0,UINT32_MAX,&after)||!integer(p,"throughSeq",0,UINT32_MAX,&through)||!integer(p,"maxItems",1,20,&maxitems)||!integer(p,"maxBytes",1,8192,&maxbytes)||after>through||through>last_seq()||after<acked||after>served){*error="EVENT_CURSOR_INVALID";return NULL;}
        cJSON *r=cJSON_CreateObject(),*events=cJSON_AddArrayToObject(r,"events");uint32_t to=after;
        for(uint32_t i=0;i<store->event_count;i++){
            focus_event_record_t *event=&store->events[i];if(event->event_seq<=after||event->event_seq>through)continue;
            if(event->event_seq!=to+1){cJSON_Delete(r);*error="EVENT_CURSOR_INVALID";return NULL;}
            if(cJSON_GetArraySize(events)>=maxitems)break;
            cJSON *obj=cJSON_Parse(event->json);if(!obj){cJSON_Delete(r);*error="INVALID_SESSION";return NULL;}cJSON_AddItemToArray(events,obj);
            char *encoded=cJSON_PrintUnformatted(r);size_t n=encoded?strlen(encoded):SIZE_MAX;free(encoded);
            /* Reserve room for envelope, page cursor fields and identities. */
            if(n+640>(size_t)maxbytes){cJSON_DeleteItemFromArray(events,cJSON_GetArraySize(events)-1);if(!cJSON_GetArraySize(events)){cJSON_Delete(r);*error="MESSAGE_TOO_LARGE";return NULL;}break;}to=event->event_seq;
        }
        cJSON_AddNumberToObject(r,"fromSeq",after+1);cJSON_AddNumberToObject(r,"toSeq",to);cJSON_AddBoolToObject(r,"more",to<through);cJSON_AddNumberToObject(r,"worldRevision",last_seq());
        if(to>served){if(save_cursor("served",to)!=ESP_OK){cJSON_Delete(r);*error="STORAGE_FULL";return NULL;}served=to;}
        *response_type="EVENTS_PAGE";return r;
    }
    if(!strcmp(type,"ACK_EVENTS")){
        int64_t through;if(!integer(p,"throughSeq",0,UINT32_MAX,&through)){*error="ACK_OUT_OF_RANGE";return NULL;}
        *response_type="ACK_RESULT";
        for(uint32_t i=0;i<ack_history.count;i++)if(ack_history.items[i].through==through){
            if(focus_storage_ack(store,acked)!=ESP_OK){*error="STORAGE_FULL";return NULL;}focus_runtime_refresh_events();return ack_result(&ack_history.items[i]);
        }
        if(through<acked||through>served||through>last_seq()){*error="ACK_OUT_OF_RANGE";return NULL;}
        ack_record_t record={.through=through,.first=last_seq()+1,.pending=0};
        for(uint32_t i=0;i<store->event_count;i++)if(store->events[i].event_seq>through){if(!record.pending)record.first=store->events[i].event_seq;record.pending++;}
        /* One blob atomically records both the acknowledged watermark and reply.
         * Compaction follows it; replay after power loss returns the same reply. */
        typeof(ack_history) next=ack_history;
        if(next.count==16){memmove(next.items,next.items+1,15*sizeof(next.items[0]));next.count--;}
        next.items[next.count++]=record;
        focus_storage_capacity_t ack_capacity;
        esp_err_t e=focus_storage_preflight_ack(store,(uint32_t)through,
                                                sizeof(next),&ack_capacity);
        if(e==ESP_OK)e=nvs_set_blob(store->handle,"ack_history",&next,sizeof(next));
        if(e==ESP_OK)e=nvs_commit(store->handle);
        if(e!=ESP_OK){*error="STORAGE_FULL";return NULL;}ack_history=next;acked=through;
        if(focus_storage_ack(store,through)!=ESP_OK){*error="STORAGE_FULL";return NULL;}focus_runtime_refresh_events();return ack_result(&record);
    }
    if(!strcmp(type,"GET_TASK_COMPLETIONS")){
        if(!focus_completion_client_capable()){*error="CLIENT_CAPABILITIES_REQUIRED";return NULL;}
        int64_t max_items,max_bytes;if(!cJSON_IsObject(p)||cJSON_GetArraySize(p)!=2||!integer(p,"maxItems",1,10,&max_items)||!integer(p,"maxBytes",1,8192,&max_bytes)){*error="INVALID_TASK_COMPLETION_REQUEST";return NULL;}
        cJSON *r=completion_page(max_items,max_bytes,error);if(!r)return NULL;*response_type="TASK_COMPLETIONS_PAGE";return r;
    }
    if(!strcmp(type,"ACK_TASK_COMPLETIONS")){
        if(!focus_completion_client_capable()){*error="CLIENT_CAPABILITIES_REQUIRED";return NULL;}
        const cJSON *array=get(p,"receipts");int count=cJSON_IsArray(array)?cJSON_GetArraySize(array):0;
        if(!cJSON_IsObject(p)||cJSON_GetArraySize(p)!=1||count<1||count>10){*error="INVALID_TASK_COMPLETION_ACK";return NULL;}
        focus_completion_receipt_t *receipts=calloc((size_t)count,sizeof(*receipts));if(!receipts)return NULL;
        bool valid=true;for(int index=0;index<count;++index){
            const cJSON *item=cJSON_GetArrayItem(array,index);const cJSON *event_id=get(item,"eventId"),*status=get(item,"status"),*message=get(item,"message");
            if(!cJSON_IsObject(item)||cJSON_GetArraySize(item)!=3||!cJSON_IsString(event_id)||!focus_completion_valid_uuid(event_id->valuestring)||!cJSON_IsString(status)||!cJSON_IsString(message)||strlen(message->valuestring)>=FOCUS_COMPLETION_MESSAGE_BYTES){valid=false;break;}
            receipts[index].status=focus_completion_receipt_status_parse(status->valuestring);if(receipts[index].status==FOCUS_COMPLETION_RECEIPT_NONE){valid=false;break;}
            snprintf(receipts[index].event_id,sizeof(receipts[index].event_id),"%s",event_id->valuestring);snprintf(receipts[index].message,sizeof(receipts[index].message),"%s",message->valuestring);
        }
        if(!valid){free(receipts);*error="INVALID_TASK_COMPLETION_ACK";return NULL;}
        focus_completion_ack_issue_t issue;esp_err_t ack_error=focus_completion_ack(receipts,(size_t)count,&issue);
        if(ack_error!=ESP_OK){free(receipts);*error=issue==FOCUS_COMPLETION_ACK_ISSUE_NOT_SERVED?"TASK_COMPLETION_NOT_SERVED":issue==FOCUS_COMPLETION_ACK_ISSUE_CONFLICT?"TASK_COMPLETION_ACK_CONFLICT":issue==FOCUS_COMPLETION_ACK_ISSUE_INVALID?"INVALID_TASK_COMPLETION_ACK":"STORAGE_FULL";return NULL;}
        cJSON *r=cJSON_CreateObject(),*ids=r?cJSON_AddArrayToObject(r,"acknowledgedIds"):NULL;if(!r||!ids){free(receipts);cJSON_Delete(r);return NULL;}
        for(int index=0;index<count;++index){
            cJSON_AddItemToArray(ids,cJSON_CreateString(receipts[index].event_id));
        }
        free(receipts);*response_type="TASK_COMPLETIONS_ACK_RESULT";return r;
    }
    *error="UNSUPPORTED_MESSAGE";return NULL;
}
