#include "protocol_test_uart.h"
#include "sdkconfig.h"
#include "focus_protocol.h"
#include "mbedtls/base64.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
bool protocol_test_uart_command(const char *line) {
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    if(strncmp(line,"@REQ ",5))return false;
    uint8_t *request=malloc(8193),*response=NULL;size_t n=0,response_n=0;
    if(request&&mbedtls_base64_decode(request,8192,&n,(const uint8_t *)line+5,strlen(line+5))==0&&focus_protocol_handle_json(request,n,&response,&response_n,NULL)==ESP_OK){
        size_t capacity=4*((response_n+2)/3)+1,encoded_n=0;uint8_t *encoded=malloc(capacity);
        if(encoded&&mbedtls_base64_encode(encoded,capacity,&encoded_n,response,response_n)==0){printf("@RES %.*s\n",(int)encoded_n,encoded);fflush(stdout);}free(encoded);
    }else{printf("@ERR INVALID_REQUEST\n");fflush(stdout);}
    free(request);free(response);return true;
#else
    (void)line;return false;
#endif
}
