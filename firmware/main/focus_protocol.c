#include "focus_protocol.h"
#include "focus_sync.h"
#include "focus_runtime.h"
#include "focus_protocol_cache.h"
#include "focus_protocol_rules.h"
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <stdio.h>
#include "esp_heap_caps.h"
static char *response_copy(const char *s) { size_t n=strlen(s)+1; char *p=heap_caps_malloc(n,MALLOC_CAP_SPIRAM|MALLOC_CAP_8BIT);if(p)memcpy(p,s,n);return p; }

/* Dispatcher and cache are confined to the main task. BLE never touches NVS. */
static focus_protocol_cache_t response_cache;
static const cJSON *get(const cJSON *o,const char *k){return cJSON_GetObjectItemCaseSensitive(o,k);}
static const char *text(const cJSON *o,const char *k){const cJSON *v=get(o,k);return cJSON_IsString(v)?v->valuestring:"";}
static bool request_may_change_ui(const char *kind){
    /* Keep this allow-list deliberately narrow.  Every other request may
     * mutate runtime/UI state, including a partially committed request that
     * ultimately returns an error or cannot serialize its response. */
    return strcmp(kind,"HELLO")&&strcmp(kind,"GET_SESSION_STATE")&&
           strcmp(kind,"GET_EVENTS")&&strcmp(kind,"GET_TASK_COMPLETIONS")&&
           strcmp(kind,"TASK_QUEUE_STAGE");
}
static bool valid_utf8(const uint8_t *s,size_t n){
    for(size_t i=0;i<n;){uint32_t c=s[i++];int tail=0;uint32_t min=0;
        if(c<128){if(!c)return false;continue;}
        if(c>=0xc2&&c<=0xdf){tail=1;min=128;c&=31;}else if(c>=0xe0&&c<=0xef){tail=2;min=2048;c&=15;}else if(c>=0xf0&&c<=0xf4){tail=3;min=65536;c&=7;}else return false;
        while(tail--){if(i>=n||(s[i]&0xc0)!=0x80)return false;c=(c<<6)|(s[i++]&63);}if(c<min||c>0x10ffff||(c>=0xd800&&c<=0xdfff))return false;
    }return true;
}
static bool unique_keys(const cJSON *o,int depth){if(depth>24)return false;const cJSON *a,*b;cJSON_ArrayForEach(a,o){if(cJSON_IsObject(o))for(b=a->next;b;b=b->next)if(a->string&&b->string&&!strcmp(a->string,b->string))return false;if((cJSON_IsObject(a)||cJSON_IsArray(a))&&!unique_keys(a,depth+1))return false;}return true;}
esp_err_t focus_protocol_handle_json(const uint8_t *request,size_t n,uint8_t **out,size_t *out_len,bool *ui_changed){
    if(!out||!out_len) { return ESP_ERR_INVALID_ARG; }
    *out=NULL;*out_len=0;
    if(ui_changed)*ui_changed=false;
    if(!request||!n||n>8192||!valid_utf8(request,n))return ESP_ERR_INVALID_ARG;
    char *input=malloc(n+1);if(!input)return ESP_ERR_NO_MEM;memcpy(input,request,n);input[n]=0;
    const char *end=NULL;cJSON *req=cJSON_ParseWithLengthOpts(input,n+1,&end,true);free(input);
    const char *error=NULL,*type="ERROR";cJSON *payload=NULL;bool cacheable=false;char digest[65];focus_sync_hash(request,n,digest);
    const char *mid=text(req,"messageId"),*kind=text(req,"type");focus_storage_t *s=focus_runtime_storage();
    const cJSON *version=get(req,"protocol"),*major=get(version,"major"),*minor=get(version,"minor");
    if(!cJSON_IsObject(req)||!unique_keys(req,0)||!strlen(mid)||strlen(mid)>80||!strlen(kind)||!cJSON_IsObject(get(req,"payload"))||!cJSON_IsNumber(major)||major->valuedouble!=1||!cJSON_IsNumber(minor)||minor->valuedouble!=1)error="INVALID_ENVELOPE";
    else if(strcmp(kind,"HELLO")&&(strcmp(text(req,"deviceId"),s->device_id)||strcmp(text(req,"worldId"),s->world_id)||!cJSON_IsNumber(get(req,"worldEpoch"))||get(req,"worldEpoch")->valuedouble!=s->epoch))error="IDENTITY_MISMATCH";
    if(!error){
        const char *cached_response=NULL;
        focus_protocol_cache_result_t cache_result=focus_protocol_cache_lookup(
            &response_cache,mid,digest,&cached_response);
        if(cache_result==FOCUS_PROTOCOL_CACHE_CONFLICT)error="MESSAGE_ID_CONFLICT";
        else if(cache_result==FOCUS_PROTOCOL_CACHE_HIT){*out=(uint8_t *)response_copy(cached_response);if(*out)*out_len=strlen((char *)*out);cJSON_Delete(req);return *out?ESP_OK:ESP_ERR_NO_MEM;}
        if(!error){
            /* Set this before dispatch: several durable operations can
             * change visible state before a later storage/allocation step
             * fails.  The caller must still redraw in that case. */
            if(ui_changed)*ui_changed=request_may_change_ui(kind);
            focus_sync_set_request_context(mid);payload=focus_sync_dispatch(kind,get(req,"payload"),&type,&error);cacheable=true;
        }
    }
    if(error){cJSON_Delete(payload);payload=cJSON_CreateObject();cJSON_AddStringToObject(payload,"code",error);cJSON_AddStringToObject(payload,"detail",error);cJSON_AddBoolToObject(payload,"retryable",focus_protocol_error_retryable(error));type="ERROR";}
    if(!payload){cJSON_Delete(req);return ESP_ERR_NO_MEM;}
    cJSON *res=cJSON_CreateObject(),*ver=cJSON_AddObjectToObject(res,"protocol");cJSON_AddNumberToObject(ver,"major",1);cJSON_AddNumberToObject(ver,"minor",1);cJSON_AddStringToObject(res,"messageId",*mid?mid:"invalid");cJSON_AddStringToObject(res,"type",type);cJSON_AddStringToObject(res,"deviceId",s->device_id);cJSON_AddStringToObject(res,"worldId",s->world_id);cJSON_AddNumberToObject(res,"worldEpoch",s->epoch);cJSON_AddItemToObject(res,"payload",payload);
    char *encoded=cJSON_PrintUnformatted(res);cJSON_Delete(res);
    if(!encoded||strlen(encoded)>8192){free(encoded);cJSON_Delete(req);return ESP_ERR_INVALID_SIZE;}
    if(cacheable&&(!error||!focus_protocol_error_retryable(error))){char *copy=response_copy(encoded);if(copy&&!focus_protocol_cache_store(&response_cache,mid,digest,copy,heap_caps_free))heap_caps_free(copy);}
    cJSON_Delete(req);*out=(uint8_t *)encoded;*out_len=strlen(encoded);return ESP_OK;
}

void focus_protocol_connection_reset(void)
{
    focus_protocol_cache_reset(&response_cache, heap_caps_free);
    focus_sync_connection_reset();
}
