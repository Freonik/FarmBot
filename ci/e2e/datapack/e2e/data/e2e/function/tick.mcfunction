# game-tick clock and per-tick bookkeeping of the entities tagged e2e_track (see e2e.py drop_wave)
scoreboard players add #t e2e_t 1
execute as @e[tag=e2e_track] unless score @s e2e_born matches 1.. run scoreboard players operation @s e2e_born = #t e2e_t
execute as @e[tag=e2e_track] run scoreboard players operation #lastborn e2e_t > @s e2e_born
execute if score #firstborn e2e_t matches -1 as @e[tag=e2e_track,limit=1] run scoreboard players operation #firstborn e2e_t = @s e2e_born
execute store result score #alive e2e_t if entity @e[tag=e2e_track]
execute store result score #evo e2e_t if entity @e[tag=e2e_track,type=minecraft:evoker]
execute store result score #witch e2e_t if entity @e[tag=e2e_track,type=minecraft:witch]
execute if score #alive e2e_t matches 1.. run scoreboard players set #seen e2e_t 1
execute if score #evo e2e_t matches 1.. run scoreboard players set #evoseen e2e_t 1
execute if score #witch e2e_t matches 1.. run scoreboard players set #witchseen e2e_t 1
scoreboard players operation #d e2e_t = #prev e2e_t
scoreboard players operation #d e2e_t -= #alive e2e_t
scoreboard players operation #maxd e2e_t > #d e2e_t
scoreboard players operation #prev e2e_t = #alive e2e_t
execute if score #armed e2e_t matches 1 if score #alive e2e_t matches 0 if score #zero e2e_t matches -1 run scoreboard players operation #zero e2e_t = #t e2e_t
execute if score #evoseen e2e_t matches 1 if score #evo e2e_t matches 0 if score #evo0 e2e_t matches -1 run scoreboard players operation #evo0 e2e_t = #t e2e_t
execute if score #witchseen e2e_t matches 1 if score #witch e2e_t matches 0 if score #witch0 e2e_t matches -1 run scoreboard players operation #witch0 e2e_t = #t e2e_t
