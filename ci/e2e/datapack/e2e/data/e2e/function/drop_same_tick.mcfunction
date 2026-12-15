# macro: summon $(n) (1..5) mobs of $(type) in ONE tick at the execution position (drop_wave same_tick)
$summon $(type) ~ ~ ~ {Health:1f,PersistenceRequired:1b,Tags:["$(tag)","e2e_track"]$(extra)}
$execute if score #n_left e2e_t matches 2.. run summon $(type) ~ ~ ~ {Health:1f,PersistenceRequired:1b,Tags:["$(tag)","e2e_track"]$(extra)}
$execute if score #n_left e2e_t matches 3.. run summon $(type) ~ ~ ~ {Health:1f,PersistenceRequired:1b,Tags:["$(tag)","e2e_track"]$(extra)}
$execute if score #n_left e2e_t matches 4.. run summon $(type) ~ ~ ~ {Health:1f,PersistenceRequired:1b,Tags:["$(tag)","e2e_track"]$(extra)}
$execute if score #n_left e2e_t matches 5.. run summon $(type) ~ ~ ~ {Health:1f,PersistenceRequired:1b,Tags:["$(tag)","e2e_track"]$(extra)}
