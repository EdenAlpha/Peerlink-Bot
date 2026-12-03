/* Owned inputs from all 44 real shipped database tables. The original
 * database builders parse the unchanged records and set their own completion
 * state. The host does not assign any native loading/completion/match flags. */
#include "database_input.h"
#include "engine_version.h"

#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

typedef __UINTPTR_TYPE__ uptr;
typedef __SIZE_TYPE__ usize;
typedef unsigned int u32;

enum { DATABASE_TABLE_COUNT = 44 };

struct DatabaseProfile {
    uintptr_t create_owner;
    uintptr_t get_owner;
    uintptr_t configure_owner;
    uintptr_t initialize_context;
    uintptr_t initialize_table;
    uintptr_t destroy_table;
    uintptr_t allocate_array;
    uintptr_t build_database;
    uintptr_t find_stadium;
    uintptr_t table_names;
    uintptr_t table_strides;
    uintptr_t stadium_count;
};

/* The verified builds retain the owner, table and build-context layouts.
 * The work object, code addresses and record-size table are version-specific. */
static const struct DatabaseProfile profile_1111 = {
    .create_owner = 0x82468a4,
    .get_owner = 0x82468d4,
    .configure_owner = 0x82468e0,
    .initialize_context = 0x8249248,
    .initialize_table = 0x8291b90,
    .destroy_table = 0x8291bf4,
    .allocate_array = 0x8c1bff0,
    .build_database = 0x825a334,
    .find_stadium = 0x823e524,
    .table_names = 0xcd5f20,
    .table_strides = 0xcd5fd0,
    .stadium_count = 0x319db64,
};

static const struct DatabaseProfile profile_1120 = {
    .create_owner = 0x847fb28,
    .get_owner = 0x847fb58,
    .configure_owner = 0x847fb64,
    .initialize_context = 0x84824cc,
    .initialize_table = 0x84caea8,
    .destroy_table = 0x84caf0c,
    .allocate_array = 0x8e56b70,
    .build_database = 0x849364c,
    .find_stadium = 0x8477788,
    .table_names = 0xcc5a70,
    .table_strides = 0xcc5b20,
    .stadium_count = 0x31a533c,
};

static const struct DatabaseProfile *database_profile(void) {
    switch (peerlink_engine_version()) {
        case PEERLINK_ENGINE_1111: return &profile_1111;
        case PEERLINK_ENGINE_1120: return &profile_1120;
        default: return NULL;
    }
}

static uintptr_t database_owner(uintptr_t base, const struct DatabaseProfile *profile) {
    return ((uintptr_t (*)(void))(base + profile->get_owner))();
}

static uintptr_t database_work(uintptr_t owner) {
    return owner ? *(const uintptr_t *)(owner + 0x40) : 0;
}

uint32_t peerlink_game_database_stage(uintptr_t base) {
    const struct DatabaseProfile *profile = database_profile();
    if (!base || !profile) return 0;
    const uintptr_t owner = database_owner(base, profile);
    return owner ? *(const volatile uint32_t *)(owner + 0x30) : 0;
}

bool peerlink_game_database_has_stadiums(uintptr_t base) {
    const struct DatabaseProfile *profile = database_profile();
    if (!base || !profile) return false;
    const uintptr_t work = database_work(database_owner(base, profile));
    return work && *(const uint32_t *)(work + profile->stadium_count) != 0;
}

__attribute__((visibility("default")))
long peerlink_game_database_input(uptr base,const char *directory) {
 const struct DatabaseProfile *profile = database_profile();
 if (!base || !directory || !profile) return -1;
 uintptr_t owner = database_owner(base, profile);
 if (!owner) {
    ((void (*)(void))(base + profile->create_owner))();
    owner = database_owner(base, profile);
 }
 if (owner && !database_work(owner)) {
    ((void (*)(uintptr_t, uint32_t))(base + profile->configure_owner))(owner, 0);
 }
 const uintptr_t work = database_work(owner);
 if (!work || *(const uint32_t *)(work + profile->stadium_count)) return -2;
 unsigned char *context=calloc(1,0x40),*outer=calloc(1,0x58);
 uptr *hub=calloc(DATABASE_TABLE_COUNT,sizeof(*hub));
 if(!context||!outer||!hub){free(context);free(outer);free(hub);return -3;}
 long result=-4;u32 made=0;usize total=0;
 ((void (*)(void *))(base + profile->initialize_context))(context);
 const uintptr_t names = base + profile->table_names;
 const uint32_t *strides = (const uint32_t *)(base + profile->table_strides);
 for(u32 kind=0;kind<DATABASE_TABLE_COUNT;kind++){
  const int32_t relative = ((const int32_t *)names)[kind];
  const char *name = (const char *)(names + relative);
  usize length=0;while(length<100&&name[length])length++;
  const uint32_t stride = strides[kind];
  if(length<5||length==100||!stride)goto cleanup;
  char path[512];int written=snprintf(path,sizeof(path),"%s/%.*s.decoded",directory,(int)length-4,name);
  if(written<=0||(usize)written>=sizeof(path))goto cleanup;
  FILE *f=fopen(path,"rb");if(!f)goto cleanup;
  if(fseek(f,0,SEEK_END)){fclose(f);goto cleanup;}
  long bytes=ftell(f);
  if(bytes<0||bytes%stride||bytes/stride>200000||fseek(f,0,SEEK_SET)){fclose(f);goto cleanup;}
  void *table=calloc(1,0x40);if(!table){fclose(f);goto cleanup;}
  ((void (*)(void *, const char *, size_t))(base + profile->initialize_table))(table, NULL, stride);
  hub[kind]=(uptr)table;made++;
  if(bytes){
   void *data = ((void *(*)(size_t))(base + profile->allocate_array))((size_t)bytes);
   if(!data){fclose(f);goto cleanup;}
   *(uptr*)((unsigned char*)table+0x28)=(uptr)data;
   if(fread(data,1,(usize)bytes,f)!=(usize)bytes){fclose(f);goto cleanup;}
  }
  *(u32*)((unsigned char*)table+0x30)=(u32)(bytes/stride);
  total+=(usize)bytes;fclose(f);
 }
 *(uptr*)(context+8)=work;
 *(uptr*)(context+0x10)=(uptr)hub;
 *(uptr*)(outer+0x48)=(uptr)context;
 dprintf(STDERR_FILENO,"ORIGINAL_DATABASE_INPUT tables=%u decoded_bytes=%zu\n",made,total);
 ((void (*)(void *))(base + profile->build_database))(outer);
 const uint32_t stadiums = *(const uint32_t *)(work + profile->stadium_count);
 const uintptr_t stadium = ((uintptr_t (*)(uintptr_t, uint32_t))(base + profile->find_stadium))(work, 101);
 dprintf(STDERR_FILENO,"ORIGINAL_DATABASE_BUILD completed=%u stadiums=%u stadium_101_found=%u\n",
         (unsigned)context[0x20],stadiums,(unsigned)(stadium!=0));
 result=context[0x20]&&stadium?(long)made:-5;
cleanup:
 for (uint32_t i = 0; i < made; ++i) {
    ((void (*)(void *))(base + profile->destroy_table))((void *)hub[i]);
    free((void *)hub[i]);
 }
 free(hub);free(outer);free(context);return result;
}
