#pragma once
#include "game.h"
#include "esp_err.h"
esp_err_t storage_init(Game *g);
esp_err_t storage_save(const Game *g);
esp_err_t storage_qa_begin(Game *g);
esp_err_t storage_qa_end(Game *g);
esp_err_t storage_qa_resume(Game *g);
