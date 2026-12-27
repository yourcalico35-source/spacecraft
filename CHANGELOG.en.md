# Changelog

## SpaceCraft 0.4.0

> **Required update on both sides.** The server and every player must run 0.4.0, otherwise the connection is refused. Remove the old `spacecraft-0.3.0.jar` from your `mods` folder.

### New features

**Eighteen blocks at their Space Engineers size**
- Blocks you already placed do not change: same size, same contents. Your old blueprints still build the old models.
- Conveyors connect to the ports drawn on these blocks, and only there. The beacon, the antenna, the solar panels and the landing gear have none.
- **Large Cargo Container** (3 × 3 × 3): 729 slots instead of 54, in a window that scrolls with the wheel, the bar or the keyboard. More expensive and heavier.
- **Oxygen and hydrogen tanks** (2 tall): capacity doubled, 40,000 and 100,000 L, for twice the components.
- **Solar panels** (4 × 2, on legs): same price, and the same output as the old ones in full sun (see Changes). Half in the shade, a panel makes half as much. It faces the sky on the floor, and backs onto the wall on a wall.
- **O2/H2 Generator** (2 tall), **Hydrogen Engine** and **Piston** (2 long): same price, and the same performance as the old ones. The piston connects to conveyors at the rear.
- **Beacon** (2 tall), **Antenna** (6 tall, 2 deep) and **Medical Room** (2 × 2): same range and same services, but more expensive and heavier.
- **Ship Drill** (3 long), **Ship Welder**, **Ship Grinder** and **Missile Launcher** (2 long): they work and fire as before. Conveyors connect to the rear block. The drill and the launcher cost more, and the drill weighs 5 t instead of 2.5 t.
- **Landing Gear** (3 long, 2 tall): more expensive, and 2 t instead of 0.7 t. It still holds only one thing at a time. Between two ships, **P** picks yours first.
- **Gatling Turret** and **Missile Turret** (3 × 3 × 3): same damage, fire rate, range and mass, but more expensive. They mount on a floor, a wall or a ceiling. Their head tilts down far enough to hit a monster at their foot. A block right in front of them blocks their fire.
- Airtightness: the antenna and the turrets seal a hull only from below. The spot in front of the Medical Room's screen lets air through.
- Programs: counting the items of the Large Cargo Container, or reading its fill level, costs more instructions than for a small one.

**Screens for your programs**
- Three thin screens (1×1, 2×1 and 3×2) for walls, floors and ceilings. A Programmable Block shows text and bars on them: ore stock, battery charge… Ready-to-copy examples in the README.
- If the program stops or fails, its last page stays, greyed out, with a banner that says so.

**New detailed models**
- 24 single-cell blocks (container, connector, gyroscope, joints, suspensions, logic blocks…) and the Assembler get a detailed model. Doors and tubes are repainted.
- The blocks that were already detailed are redrawn in the same style: cockpit, cabin, seats, Remote Control, Camera, Conveyor Sorter, batteries, Refinery, reactors, Survival Kit and thrusters.
- The blocks you already placed take the new look. Size, price and connections stay the same.

**Every container from one right-click**
- **Linked containers:** right-click a cargo container, and a panel on the left shows every container on the same network: touching, joined by tubes, behind a sorter, or aboard a docked ship. Each row gives the name, the most common item and how full it is.
- Click a row to open that container instead, even far away: no need for the K menu. The stack held on your cursor follows you from one to the next.
- In multiplayer, containers you are not allowed to open do not appear.

**Ship limit: delete your debris**
- `/spacecraft ship limit` now shows the ID of every ship and base that counts for you.
- **New command** `/spacecraft ship limit delete <ID>`: deletes one of your grids forever, even far away. Clicking the ID prepares the command, and you have to confirm.
- The command first describes what will be lost. If the grid has grown in the meantime, it is described again instead of being deleted.
- Everything inside is lost and nothing is refunded. Nobody may be aboard, and every functional block must belong to your crew.
- Around a base, Minecraft blocks (walls, chests and their contents) stay in place.

**Gravity angle**
- **Gravity Generator:** tilt gravity forward, backward, left or right from its screen. 5° per click, 15° with Shift; at 90° or 180°, it switches to another face without turning the block.
- An arrow in the world and a sentence on the screen tell where it pulls.
- Aboard a ship, you stand and walk normally up to 45°. Beyond that, you slide, then fall. Rovers feel a slope.
- In a station, only the downward share acts; the screen gives the percentage.
- Generators you already placed do not change.

**Six toolbars per seat**
- **Ctrl + 1 to 6** switches toolbars whenever you are at the controls: cockpit, pilot seat or remote drone. That makes 54 slots instead of 9. Your current toolbar becomes toolbar 1.
- Set them up in the K menu, "Toolbar" tab. An equipped weapon or tool stays in hand when you switch toolbars.

**Copy and paste the settings of every block**
- "Copy" and "Paste" now also work for the Rotor, Hinge, Piston, Timer Block, Sensor, Event Controller, Button Panel, Programmable Block, Projector, Remote Control, Gravity Generator, Beacon and Antenna. Action lists, a program's text and a sorter's item list are copied too.
- Pasting never starts anything: a joint is locked, a program and a timer are stopped, until you start them again. A sorter or gravity generator that is switched on, or an engaged autopilot, follows its new settings at once; a sorter that was letting nothing through is switched off. A connector's Throw out mode, which destroys items, is not pasted.

**Suits**
- **Jetpack flight pose:** with or without a suit look, your body leans into its movement, banks in turns and stretches its legs before landing. Everyone sees it. In zero gravity, only the arms and legs move. Based on the SpaceCraft Suit addon by **Maxou**.
- **Folding helmet**, the fifteenth suit helmet: it folds away plate by plate behind the ears when you open it. Based on the SpaceCraft Suit addon by **Maxou**.

**Conveyor Sorter: blacklist**
- Two buttons above the sorter's list: "Let through" (only these items pass, as before) or "Block" (everything passes except them). Switching keeps your 18 slots.
- Assembler requests follow the same rule: a blocked item does not cross the sorter.
- Sorters you have already placed do not change. Careful: with "Block", an empty list lets everything through.
- Programs: actions `blacklist_on`, `blacklist_off`, `blacklist_toggle` and property `blacklist`.

**Crafting table and furnaces aboard**
- Minecraft's Crafting Table, Furnace, Blast Furnace and Smoker can be placed on a ship, open with a right-click there, and leave with it when you assemble.
- Furnaces smelt as they do on the ground, in flight or parked: same recipes, fuels, times and experience. They do not connect to conveyors or power.
- In multiplayer, only the ship's owner, their team and operators can open its furnaces. The Crafting Table is open to everyone.
- A Crafting Table or furnace placed against a base, or against a ship about to be assembled, is now part of it, like planks or a barrel. Leave a block of air to keep it separate.
- A lone machine with a Crafting Table or furnace against it therefore counts as a base towards the ship and base limit. In multiplayer, a furnace placed against the ship by a player outside your team makes assembly fail.
- A tilted ship cannot be disassembled if the front of a furnace points up or down: level it first.

**Shield and force fields**, based on the addon by **Maxou**
- **Shield Generator:** place it on a ship and it takes shots, blasts and crashes instead of the hull. The bigger the ship, the larger its reserve and the more power it uses. It also covers whatever your rotors, hinges and pistons carry, but not a docked ship.
- Above half of its reserve it stops everything; below that, less and less. Once drained, it breaks and comes back 20 seconds later. Its reserve is shown at the pilot seat.
- **Force Field Frame:** place it all around an opening, and a veil holds the air and water in. Players, creatures, items, shots and ships go through: it is not a door. One click turns it on or off. Without power, it holds for 3 seconds.
- **Sounds of their own**, heavy and dull, instead of the addon's: the shield rises, takes hits, breaks and hums; the veil turns on, turns off and answers whatever goes through it. Even in a big fight, they do not drown out the other sounds.
- Did you use the addon? Remove its jar: your blocks are converted when the world loads. Back up your world first.

**K menu: control several blocks**
- With several blocks selected (Shift+click, Ctrl+click): **"Switch all on"** and **"Switch all off"**, with the number of blocks that are on. Handy to cut all your thrusters.
- The actions they share are there too: lock connectors, open doors… One click applies to all of them.
- **Select a whole group**: click its name when the menu opens, or Shift+click its tag.
- Action names are shown in full, and blocks with many actions, such as suspensions, now show them all: scroll with the mouse wheel.
- Very large builds: the list stops at 1,024 blocks, and an admin can now raise it up to 4,000: `/spacecraft config terminal.max_blocks 4000`.

**Sounds and refining**
- **New sounds:** placing, dismantling, hitting or walking on a block from the mod now sounds heavy and muted, depending on its material (ores are unchanged). Doors, buttons, tools, weapons, explosions, reactors and screens also have their own sounds instead of Minecraft's.
- The refinery and the survival kit now refine raw ore blocks: the mod's own and Minecraft's Blocks of Raw Iron, Gold and Copper. A block gives as much as its 9 raw ores and takes 9 times as long. The machines also pull them from containers linked by conveyors, just like ores.

### Changes

- **Lower power output**, for blocks already placed too: Solar Panel 20 kW (was 40), Advanced Solar Panel 40 kW (was 100), Hydrogen Engine 500 kW (was 1 MW), Small Reactor 1 MW (was 1.5), Large Reactor 5 MW (was 12). At full power, a uranium ingot lasts 5 minutes in the Small Reactor and 1 minute in the Large one. Batteries do not change. Check your large ships before taking off.
- The detailed blocks let light through: a base closed off by connectors or air vents is no longer pitch black inside. Its airtightness does not change.
- The Programmable Block, Timer Block, Event Controller, Button Panel and Projector are placed upright, facing you, even when you aim at the floor or the ceiling. The construction tool still rotates them every way.
- The solid shape of the two seats and the camera follows their new design: you no longer bump into them in quite the same places.
- All turrets, old ones included, aim at the upper body of a monster too low to be aimed at in the middle. They leave a target out of reach as soon as another one can be hit.
- **Turrets: "Target mobs" button**, in each turret's screen. Set to No, it stops shooting at monsters and only aims at the players or ships you allowed. Turrets you already placed keep targeting monsters until you change it. "Target ships" moves to the second page of the settings.
- Guided missiles now lead a running player instead of aiming at where they stand.
- **Programmable Block:** the mouse wheel scrolls the program, and Shift + wheel moves it sideways.
- **Operators**: `/spacecraft gas fill hydrogen 20` fills every hydrogen tank within 20 blocks of you, on the ground and on ships (`oxygen` for oxygen).
- **Space:** the Sun is now a cube of lava ringed with flames. It lights the Earth with a slightly warm light, stronger on the faces turned toward it, without changing the colors of the map; the far side stays in the night.
- **Blueprints, rotors, hinges and pistons:** a blueprint now keeps what a ship's joints carry, and the projector builds it. The arm is first shown in grey. Weld the base, then the head, in blue in front of it: the arm's hologram moves onto it, follows it as it moves, and is built with the hand welder or ship welders. This also works for a joint mounted on another one. The projector screen tells you how many parts are waiting for their heads. Copy your old blueprints again to add the arms. In creative, `/blueprint print` places them with the ship.
- **Blueprint preview:** the model now shows the arms too, and the block list counts them. Hover over the number of blocks to see the components needed to weld the whole blueprint.
- **Projector, layers shared by everyone:** when a player changes the layer shown, it changes for everyone who sees the projection, and for those who arrive later. You need the right to build with that projector. The layer is kept in the save, and when the base becomes a ship.
- **Connector in Throw out mode: what it throws out is now destroyed**, nothing can be recovered. The K menu and the settings screen say so. A few items come out of the port as an animation and nothing is left on the ground: the server has less to do, and there is no longer a limit on stacks in front of the port.
- **Throw out is 20 times faster:** 1,280 items per second instead of 64. A full Large Cargo Container empties in under 40 seconds. The Conveyor Sorter keeps up with it towards a connector in Throw out mode, and keeps its own speed towards containers.
- **Servers:** the `connectors.eject_items_per_second` setting now defaults to 1,280. A server that had 64, the old default, moves to 1,280; to keep 64, set it again after the update. Any other value you chose is kept.
- **Throw out waits when in doubt**, and the K menu says why: for 3 seconds after the mode is chosen, while a linked cargo container is damaged or unfinished, and while part of the build is not loaded. It never destroys what a docked ship holds or pushes, nor the other way round. In multiplayer, a connector without an owner no longer throws out anything that belongs to a player.

### Fixes

- **F5 camera of a large ship:** it no longer goes through rock and stops in front of it. It also stays on the player's side when the ship's center is inside rock, and in front of the wall in the Nether. At altitude and in space, the camera distance is unchanged; near the ground, a large ship may get a shorter one, especially with a low render distance.
- **Suffocating in your own ship:** coming back aboard with `/home`, reconnecting, respawning or being detached in a ship that has moved, turned or tilted a little no longer suffocates you. The server puts you back at the nearest free spot, aboard your ship or one of your crew's, or outside for a stranger's; in space or without air, it sends you back where you came from instead, if that spot is safe. If you are already pinned under your ship, a `/home` aboard gets you out. In singleplayer, teleporting inside a tilted ship no longer drops you through its floor, and a teleport just as you step aboard is no longer undone. A ship that lands on you still crushes you, except with weapons off (see Multiplayer). The server log now writes one line for each suffocation death, with its cause.
- **You no longer pass through blocks near a ship:** next to or aboard a ship that is tilted, moving or turning, the ground and walls always stop you. Standing on the ground near a large ship, your view stays level. When your ship carries you against rock, even tilted, the rock holds you aboard and you slide back along the deck; with no room between the two, it still crushes you.
- **Doors on a tilted ship:** in space, with the jetpack or in creative flight, you can enter and leave through a door, hatch or hole at any tilt. Before, you got stuck in front of the open door, or suffocated on the way out. In creative flight, your view now turns smoothly when you board a tilted ship, and brushing its hull no longer stops the flight.
- **Ladders and ramps:** climbing down a ladder aboard a ship no longer hurts you. You can walk onto a tilted ship from its low edge, in multiplayer too, without losing health.
- A ship travelling from Earth to space, or from one slice of space to another, no longer arrives inside another ship whose area had not finished loading: it waits a moment, then appears beside it.
- **Airtightness:** two armor or window half-faces that complete each other now seal a room, like Minecraft slabs do. A half-block ledge against the edge of a half-block ceiling, or two slopes head to tail, no longer leak. Nothing to rebuild: a room that was airtight stays airtight, with its oxygen.
- **Finding a leak:** `/spacecraft pressure debug on` shows the breach through walls, with its position, and `/spacecraft pressure info` names the block where the air escapes.
- **Advanced Battery:** its screen finally shows its real power, 16 MW out and 8 MW in. It stopped at 3.28 MW, although the battery did supply 16 MW.
- **K menu:** closing a screen just as a block opens from the list no longer leaves a frozen screen.
- **Hinges:** a detached hinge head attaches to its base again, like a rotor or piston head. If it is bent, it keeps its angle, and a new head turns to the same side as the old one, even if turning back into blocks or a merge rotated the hinge. To detach a head without the base taking it back, turn off the base's automatic head first.
- **Rotors, hinges and pistons:** if a head can't be added because the one in front belongs to another player, the message now says so instead of "the space is taken". The reason for a refusal no longer stays on the base's screen forever.
- **Projector:** the hand welder and ship welders no longer start blocks in a hidden layer. Set the projector back to "All" to let them do the rest. A block already started can be finished and repaired anywhere.
- **Blueprint preview:** clicking between the window and the preview, or releasing the button there, no longer throws the stack held on your cursor.

**Multiplayer**
- While weapons are off, crashes, flames and explosions spare non-allied players, their ships and their bases. The autopilot's "Attack" is then refused.
- **With weapons off in multiplayer, being crushed under a hull now spares other players too:** pinned under the ship of a player who is not your ally, you no longer lose health, and after three seconds the server puts you beside it if there is a free spot on your side. Your own ship, an ally's, a wreck with no owner, singleplayer and servers with weapons on are unchanged.
- Hydrogen and oxygen from a base or ship now only serve their owner and allies, docked ships included. To share, be on the same team; an unowned ship needs its own tanks.
- You must be able to see a seat to sit in it, on ships and stations alike.
- Cameras no longer name players outside your crew, nor see invisible ones outside it.
- Disassembling a ship now respects areas protected by claim mods.
- Ships, missiles and seats can no longer be created by vanilla items or blocks.
- The server now checks zero-gravity movement; turn it off with the `spacecraft:zero_gravity_movement_check` game rule.

**Blueprints**
- The author of an uploaded blueprint is always the player who sent it.
- When the blueprint storage is full, blueprints unused for 60 days make room. The message now says why one of your blueprints was removed from the server; send it again from your PC if needed.

**Docking and merging**
- A ship can no longer dock if one of its blocks would end up inside another, sloped edges included. A ladder, scaffolding, a trapdoor or two layers of snow also block it: remove them and docking is accepted right away. The message gives the position of the block in the way. Ships that are already docked stay docked.
- A lock that takes long to check may need a few moments ("Lock pending…"); press again to cancel it.
- After a refused merge, two ships wait one second before trying again with another block.

### Performance

- Smoother servers when ships fly close to the ground, land or run aground, large ones above all. They behave exactly as before.
- Lighter server load when many ships are docked, or when many refineries and survival kits are waiting for ore on the same conveyor network. The only difference in game: a refinery or survival kit with nothing to refine takes up to one second, instead of half a second, to pick up incoming ore.
- Smoother servers when ships carry many connectors or merge blocks.
- Smoother flight in space: the picture no longer stutters every 16 blocks.
- In space, the Milky Way shows up almost at once when you reopen a world or restart the game. It is computed the first time, then once after each mod update, and kept in your game's `spacecraft-cache` folder (about 10 MB, safe to delete).

## SpaceCraft 0.3.0

> **Required update on both sides.** The server and every player must run 0.3.0, otherwise the connection is refused. Remove the old `spacecraft-0.2.0.jar` from your `mods` folder.

### New features

**Remote Control (new block)**
- A control station without a seat: fly your ship from afar, as in Space Engineers. A ship that carries one becomes a drone.
- Standing and not looking at a block, **K** opens the "Remote controls" screen: the drones in range, with their distance and signal. "Take the controls", or "Link" for a drone outside the loaded area.
- An active antenna of the drone (or of what it is docked to) must reach you: 2 km at most, no relays. Only your crew's antennas link you.
- You see from the drone, hear around it, and fly it with your usual keys, its toolbar and its weapons.
- Your body stays where it is, still and vulnerable. From the drone, in first person, you cannot see it.
- **Shift** releases the drone. The session also ends if you get hurt, lose the signal, the control stops working, or someone sits at the drone's controls. It also ends, as for a drone that left your view, if the drone stays frozen for more than 2 s outside the chunks the server is running.
- No remote inventory: from the drone's terminal, no cargo container or machine opens.

**Camera (new block)**
- Seated at a station or flying a drone, **`]`** and **`[`** switch from one camera to the next (**`$`** and **`^`** on an AZERTY keyboard). **Shift** returns to the normal view.
- Zoom with the mouse wheel, from ×1 to ×20.
- **R** locks the targeted ship or block, up to 2 km. The lock lasts 60 s and is renewed by every new scan of the target.
- The camera is never airtight: mount it on the hull, never in place of a hull block.

**Cameras linked by antenna**
- "Cameras" tab of the remote controls screen: look through the cameras of your other stations and ships whose antenna reaches you, even standing.
- A station outside the loaded area is "linked" with one click, then its cameras appear.
- View and lock only: no terminal, toolbar or inventory of the other construct.

**Customizable astronaut suits, at the Medical Room**
- The Medical Room heals and dresses you: new "Customize your suit" button. Healing goes on while you choose.
- The Medical Room now tells you when it is switched off or damaged, even if the grid has power.
- 14 helmets, 12 sets of torsos, arms, legs and boots, 12 backpacks and 14 accessories (4 at a time). Two colors and 4 finishes per piece.
- Clear, opaque or tinted visor, which opens and closes with your helmet. Name or number on the chest and back.
- The suit's lights turn orange, then red, as oxygen runs low.
- "My outfits" keeps 12 outfits on your computer.
- Only the look changes: your armor and suit keep their effects.
- Based on the SpaceCraft Suit addon by **Maxou**. If you had it, remove its jar: your suit and saved outfits carry over. Suit stands do disappear: first put on any displayed suit you want to keep.

**Armored glass shapes**
- All 12 armor shapes (slope, corner, half block, 2x1 slopes…) now come in glass, for canopies and slanted windows.
- In the construction tool's palette, click the Armored Window: its shapes unfold below it. Rotate and weld them like the armor ones.
- Their full faces are airtight; a corner alone is not. Sunlight passes through them to solar panels.

**Seamless hulls and windows**
- Light armor, heavy armor and armored glass now connect to blocks of the same material: one large, plain surface with a border only along its edges. A wide window has a single frame around it.
- Slopes and the other shapes connect too, to each other and to the cubes next to them. A fold keeps its border.
- Same look in the world and aboard a ship. A block under construction connects only once it is complete.

**Paint (new tool)**
- The paint gun paints light armor, heavy armor and armored glass, cubes and shapes, on the ground and aboard ships. Right-click to paint, sneak to copy a block's paint.
- **B** opens the screen: any color, 16 finishes (chrome, carbon, rust, neon…), an eraser, and your saved colors.
- Blocks with the same paint form one surface, like seamless hulls. Glass takes the color and stays transparent.
- Paint follows the ship everywhere: assembly, disassembly, splits, merges, blueprints, printing and the projector (the hologram itself is not colored).
- Aboard a ship, only the crew can paint. Painting uses a little of your suit's battery.
- Based on the **SC Painter** mod by **g0shtj0sh** (MIT license), with thanks to its author. Worlds painted with that mod keep their colors: back up the world, then remove its jar from the `mods` folder (the game will not start with both). Only the old gun's settings are lost.

**Autopilot**
- Right-click the Remote Control: up to 32 waypoints, typed (`x y z`, `x,y,z` or `GPS:name:x:y:z:`) or picked from your GPS points.
- "One way", "Round trip" and "Patrol" modes; speed limit from 1 to 100 m/s.
- The drone brakes in time, stops 2 m from each waypoint and flies level under gravity.
- It disengages, and says so in chat, as soon as the pilot touches the movement controls or thrust is no longer enough.

**Drone missiles, no warhead**
- A drone carrying at its nose a hydrogen tank filled above 5%, or a running reactor loaded with uranium, becomes a missile.
- Lock the target with a camera, then "Attack": the drone aims at the intercept point and rams it without braking.
- The explosive block must be at the nose: hidden behind heavy armor, it does not explode.

**GS**
- Scripts read and command the Remote Control and Camera of their own construct: `autopilot`, `has_target`, `target_distance`, `scan_hit`, `scan_distance`…; `goto`, `waypoint_add`, `attack`, `scan`, `lock`…
- A script never sees a linked camera or another drone, and never takes control: `take_control` and `view` are reserved for players.
- `goto` and `waypoint_add` return false for an unreadable point or one outside the drone's level. Everything else (drone held by a player, autopilot limit, power, target, full list) is judged at the end of the run: read the result on the next run. A single run can therefore clear the list then add points, or switch targets (`target_clear`, `lock`, `attack`).
- Scans by automations (scripts, timers…) are capped: at most 4 per tick across the server, 2 per owner. The other slots stay with players.

**Passenger Seat and Passenger Cabin (new blocks)**
- Two ways to bring other players along. The **Passenger Seat** is open: the Pilot Seat, in blue and without control sticks. The **Passenger Cabin** is enclosed: the cockpit's cabin, in blue. Right-click to sit, **Shift** to get out.
- A passenger never takes the controls, even when seated first or when the pilot leaves: no flying, no toolbar, no weapons. They can look around freely and see the ship's dashboard.
- Any player can sit there, even outside the crew; an outsider does not see the ship's power, tanks or weapons.
- In the cabin, the crew breathes the ship's oxygen and recharges its suit, as in the cockpit. The open seat does not do this, like the Pilot Seat.
- Both also work in a base on the ground. A ship without a cockpit, Pilot Seat or Remote Control cannot be flown, even with passenger places.

**Raw ore blocks**
- Nickel, silicon, cobalt, magnesium, silver, platinum and uranium: 9 raw ores make a block at the crafting table, and the block gives the 9 ores back, like Minecraft's Block of Raw Iron.
- A block cannot be refined: break it down into raw ore first.

**Sorting and crafting**
- An assembler (or a survival kit) fetches what it is missing from your sorted containers, through the sorters whose list has that item. The sorter no longer takes back what its queue still needs; once the queue is done and the screen is closed, leftovers go back into the tubes and get sorted.
- The "Assembler requests" button of the sorter screen lets them through (default) or blocks them.
- Programmable block: `craft(machine, "steel_plate", 50)` orders items, `queued(…)` tells what is left to craft, `filtered(…)` reads a sorter's filter. Actions `filter_add`, `filter_remove`, `requests_on`, `requests_off` for a sorter, `queue_clear` for a machine. The guide has two programs ready to copy: keep a stock, set up a sorter.
- Ordering an item or changing a filter also works from a button, a timer or the grid terminal (K).

**Server settings**
- Remote control, far view, the number of autopilots and camera scan range can be configured (see below).

**Projector: layer by layer**
- To make building easier, show the hologram one layer at a time, or from the bottom up to the layer you choose.
- With a hand welder: **Page Up** and **Page Down** change layer, **Home** goes from "All" to "One layer" then "Up to". The same settings are on the projector screen, in the "Layers" row.
- The "Projection" panel shows the layer and what is left to build in it. The hand welder only targets the layers shown.
- Each player has their own setting. Ship welders ignore it: they build the whole blueprint.

### Changes

**Stations far from players**
- A station far from every player (chunks loaded but not simulated) is frozen: it no longer burns fuel and its batteries stay still, like vanilla blocks.

**Grid terminal (K)**
- Under "Groups", every group of the construct shows as a chip: one click puts the block in the group (green "+") or takes it out (red "×"), without retyping the group's name.
- **Ctrl+click** selects several blocks, **Shift+click** a whole range. A click on a chip then puts every selected block in the group, or takes them all out.
- Text typed in the group field filters the chips; a name that already exists, ignoring case, reuses the existing group.
- Rename, on/off, "Configure…" and actions still need a single block.
- **Thruster power**: set each thruster from 0 to 100%, alone or several at once, with "−", "+" or the gauge. At 40% it pushes and consumes 40%; its flame, flame damage and sound follow. At 0% it is off. Also in its configuration screen, the toolbar, timers and programs (`set_thrust_limit`, `thrust_limit_inc`, `thrust_limit_dec`, `thrust_limit`).
- **Power**: a new tab shows the production, consumption and batteries of the whole construct, then what each type of device draws, from the hungriest to the least. Click a type to see each of its devices.
- The power of a selected block also shows next to its state, and the sum when you select several.

**Interface size**
- Options menu, "SpaceCraft..." button: choose the size of the mod's screens and the size of its HUD, separately from Minecraft's GUI scale.
- "Same as Minecraft" by default: nothing changes until you touch it. Minecraft's own menus and HUD always keep their size, and so do the GPS and Group tabs.
- A mod screen too large for the window, such as the terminal at a large scale, now shrinks until it fits instead of running off the edges.

**Block settings**
- "Apply to all": set up one wheel, then one click gives its settings to every wheel of the same size on the grid. A message tells you how many changed.
- Each wheel keeps its own role: driven, steered, inverted directions, brakes and overrides. Name, groups and on/off stay as they are, and docked ships are not touched.
- "Copy" then "Paste" copies every setting of one wheel to another, role included, even from one vehicle to another.
- Also works for turrets, batteries, thrusters, sliding doors, hangar doors, connectors and sorters (their "Assembler requests" setting, not their list). A hangar door's length and a connector's transfer mode only go through "Paste".

**Build palette (G)**
- A block's tooltip shows its weight, plus the maximum power of blocks that supply electricity: panels, reactors, hydrogen engine, batteries.

**O2/H2 Generator**
- Six bottle slots in its screen: drop your oxygen or hydrogen bottles in, they refill on their own in one second. Right-clicking with a bottle in hand still works.

**Conveyors**
- Much lighter: a tube weighs 200 kg and a junction 450 kg, instead of one tonne each. Ships you have already built get lighter on their own.
- They also break more easily in a crash: at one tonne, a tube took hits better than heavy armor of the same integrity.

**Ship and base limit** (servers that set one)
- A single-block grid no longer counts: small debris from a ship no longer penalizes its owner. At the limit, adding a second block to it is refused.
- A base on the ground and everything its rotors, pistons and hinges carry count as one, however many there are, just like on a ship. Turning the base into a ship, or setting the ship back down, does not change the count, even at the limit. A lone rotor counts as soon as it carries a head. A head counts on its own once detached: at the limit, detaching it is refused.

**Gatling and missile turrets**
- They no longer target endermen, which teleport away from every shot and drained the ammo for nothing.

**Solar panels**
- They no longer produce anything in the Nether, whether placed or on board a ship. The same goes for other mods' dimensions without a sky.

### Fixes
- Tools held in hand were backwards: the welder, grinder and hand drill now point away from you, and the construction tool and grid converter show you their screen.
- Converting a build with pistons, rotors or hinges detached their heads, both ways. The whole build now changes state at once: every head stays attached, in the same place, with the same angle, extension and settings, even when chained or moving.
- The converter works from any part: aiming at a head converts the whole build, instead of gluing that head alone into the world. If a part cannot follow (not loaded, owned by someone else, anchored or linked elsewhere, an arm that would end up in a block), nothing is converted and a message says why. A ship docked by connector is not converted. If an arm would end up in the ground, the build is placed one block higher.
- An assembler linked to a sorter had its ingredients taken back before it was done crafting.
- Flowing water and lava destroyed conveyor tubes, the small armor 2x1 corner tip and old hangar doors left open, giving nothing back. They now stop against these blocks.
- Construction panel (welder, grinder, construction tool): long block and component names are no longer cut off. The panel widens, and the name wraps to two lines when there isn't enough room.
- A station whose battery was draining, or that ran on a reactor or a hydrogen engine, kept its chunk from unloading.
- Two cockpits in one ship: when a second player sat down, the first one lost the controls and appeared outside their seat. The first player seated now keeps the controls, the others stay seated and look around freely; if the pilot gets up, the next one takes over.
- Getting off a seat or cockpit could put you inside the blocks of another ship, or of a wall touching yours, stuck and suffocating. The exit now looks for a truly free spot; if there is none, you stay seated ("No free place to stand up") instead of ending up inside a block. This also covers a cockpit embedded in a build that is not assembled yet.
- After a crash, a ship stuck in terrain, in a tunnel or between two ships could shoot off at an impossible speed and vanish. Its speed now stays under the limit, and a ship saved at a runaway speed is stopped when it loads.
- Wheels: at the edge of a block, a wheel sank into it, 1x1 wheels most of all. It now stays on top, in all three sizes, and the suspension height you set is visible: the tire no longer shows inside the ground.
- Wheels: a wall touched by a wheel, from the side or head-on, could lift the vehicle or even flip it. It now pushes the wheel back; low steps can still be climbed.
- On board a ship, an empty-handed right click on a thruster, a gyroscope or a merge block did not open its configuration, although it does on a base. It now opens everywhere.
- Several item duplications fixed.
- A stack held on the cursor vanished if you died with one of the mod's containers open: it now drops with the rest. With a full inventory, it stayed in the old dimension when your ship changed dimension: it now follows you.
- In rare cases, a ship could change dimension without its pilot when the arrival area was not ready: the passage now waits until it is.
- A Medical Room or Survival Kit placed on a piston, rotor or hinge head, with the battery on the base (or the other way round), was treated as unpowered: your respawn point was erased when you died, and the Medical Room showed "No power". Power that comes through a joint or a locked connector now counts; a battery that is off or set to recharge only no longer does.
- Dying far from your base: if part of the build is not loaded yet, your respawn point is no longer erased. The same goes for a base powered by solar panels alone, as long as it is daytime.
- Turning a base into a ship, or setting a ship back down, lost the respawn point set at its Medical Room or Survival Kit. It now follows the station both ways, even if you were offline at the time. If you set it before 0.3.0, set it once more at the station.
- On a server, if your ship was not loaded when you died, you waited at the world spawn without protection. You are now protected there until your first action.
- Respawning aboard a ship that was not loaded: it could unload right after you arrived and drop you. It now stays loaded until you have settled in.
- Setting a respawn point at a station without power now shows a warning: if it still has no power when you die, the point is lost.
- A block placed in front of the station afterwards sent you back to the world spawn. You now respawn on top of the station if there is room.
- Wheeled vehicles: P locked a connector and set the handbrake in the same press. A vehicle hitching a trailer or leaving a dock could stay stuck, and no further press got it out. P now leaves the handbrake off when it locks or unlocks something; otherwise it toggles the handbrake as before.
- Wheeled vehicles: the HUD now counts "Wheels offline" in red, whether damaged by impacts or switched off. Before, a damaged wheel dropped out of the total, so the HUD looked normal while the vehicle could no longer move.
- Gravity generator: placed while looking straight ahead, it ended up on its side and no longer pulled towards the floor. It is now placed facing up (**a generator already lying on its side must be dismantled and placed again**). **On a ship, the field now acts on everything inside it, as in Space Engineers**: rotor head, docked ship, station, floating player or item, whether the ship is level, tilted or upside down. On a server, entering a field after a long drift no longer gets you kicked. Gravity no longer rises to 2 g inside a station that has its own generator, the field turns with a ship that is disassembled or merged, the suit shows the gravity you feel on board, and the generator's screen says when it has no effect.
- Gravity generator: **it now pulls wheeled vehicles too**. In a space station a rover used to float; it now stays on the floor and drives as it does on Earth. A ship without wheels is still not pulled. Note: a flying ship that has wheels is also pulled when it enters the field of a station or of another ship.
- Security: a tampered ship blueprint, sent by a player or dropped into the `blueprints` folder, could fill up the memory and freeze the game or the server. It is now refused right away. Your normal blueprints are unaffected.
- Projector: when a turned ship was disassembled or merged, the projection could end up beside the build, mostly with an offset or a rotation set. It now stays in place (**a projector already thrown off this way must be set up again**).

### For server admins
New settings, in `/spacecraft config`:

| Setting | Default | Purpose |
|---|---|---|
| `remote.enabled` | 1 | Remote control allowed (1) or disabled (0) |
| `remote.far_view` | 1 | View up to the antenna range (1), or only within the player's view distance (0) |
| `remote.max_autopilots_per_owner` | 8 | Autopilots engaged at once per owner (0 to 256) |
| `remote.autopilot_keep_range` | 2000 | Distance (m) within which a crew player keeps a drone on autopilot loaded |
| `cameras.max_scan_range` | 2000 | Cap of a camera's scan charge, in m (0 forbids scanning and locking) |
| `cameras.linked_view_radius` | 4 | Radius (chunks) loaded around a linked camera (0 turns linked views off) |

Operator commands: `/spacecraft remote take <x> <y> <z>`, `/spacecraft remote release`, `/spacecraft paint area <from> <to> <RRGGBB> [finish]` and `/spacecraft paint ship <ship> <RRGGBB> [finish]` (`clear` instead of the color removes the paint).

An operator is linked by any antenna and sees everyone's cameras and drones.

For server mods (such as Hangard): `RemoteSessions.isControlled`, `AutopilotController.isEngaged` and `AutopilotController.disengage` (see the README).

## SpaceCraft 0.2.0

> **Required update on both sides.** The server and every player must run 0.2.0, otherwise the connection is refused. Remove the old `spacecraft-0.1.0.jar` from your `mods` folder.

### New features

**Conveyor Sorter (new block)**
- Placed between two conveyor networks, it moves the items in its filter from back to front, and only those items.
- 18-slot whitelist filter: click a slot with an item to add it. The item is not used up.
- It pushes items by itself and uses power.
- Its screen has an on/off button and a button to clear the filter.
- Programmable in GS: `active`, `filter_count`, `filter_clear`.

**Connector: "Throw out" mode**
- When the cargo containers are full, the network sends the overflow to the connector, which drops it in front of its port. It never takes anything out of your cargo.
- Example: drill, then sorter set to stone, then connector in Throw out mode. The stone is thrown out and the ores stay in the cargo.
- At most 24 items on the ground per connector. Thrown-out items despawn after one minute.
- It stops while the connector is locked or facing another connector, and never throws items into a hull.
- Programmable in GS: `transfer_eject`.

**Towing with magnetic plates**
- While piloting, the lock key (**P**) makes your Magnetic Plates and Landing Gear grab a ship touching them at low speed, including a ship from another crew. Use it to haul back a defeated wreck.
- The grabbed ship can break free if its thrusters push harder than the pads can hold (3,000 kN per pad). Its pilot's weapons stay disabled while it is held.
- With PvP off, a player from another crew on board prevents the grab. Protected areas are respected.

**Drills mine everything**
- Ship Drills and the Hand Drill now break anything a pickaxe can break: vanilla blocks, blocks from other mods, containers, and more.
- They leave intact bedrock, unbreakable blocks, vanilla blocks that are part of a station, and anything behind a block that cannot be drilled.
- The contents of a container owned by a non-allied player drop on the ground. Protected areas are respected.

**Earth GPS waypoints visible from space**
- Your Overworld GPS waypoints, personal and shared by your group, now appear on the Earth seen from space, with the real distance.

**`/spacecraft blueprint print` command (creative)**
- In creative mode, it instantly spawns the assembled ship of one of your blueprints next to you.
- Other players' blueprints and protected copies from the auction house (HDV) are refused.

**Descriptions in the build palette**
- Each block's name is now followed by a sentence explaining what it does.

### Changes

**Vanilla blocks on ships**
- They are now weaker than Light Armor.
- They no longer repair themselves. Damage stays and follows the ship.
- They break easily in collisions: a destroyed block only drops 30% of its loot, but container contents are always dropped in full.
- In the world, a damaged vanilla block now takes one hour to repair.

**Projectiles**
- Arrows, tridents, snowballs, eggs, potions, fireballs, firework rockets, wind charges and ender pearls now hit ships instead of passing through them.
- Arrows stick in the hull and move with the ship. They do not damage blocks.
- A projectile fired from a moving ship inherits the ship's speed.
- Ender pearls can no longer get you into a closed ship. Only the crew can land in a closed room of their own ship.

**Weather**
- Rain and snow no longer fall under a ship's roof, and the rain sound is muffled there.
- Anything under cover no longer gets wet, put out or struck by lightning.

### Fixes
- **Exploit fixed (survival):** getting off a seat or cockpit during flight could let you pass through the ship's blocks.
- GS: a program calling `add_head` now gets a clear error, instead of an action that was accepted but did nothing.

### For server admins
New settings, available in `/spacecraft config`:

| Setting | Default | Purpose |
|---|---|---|
| `vanilla_blocks.ship_max_points` | 180 | Maximum durability of a vanilla block on a ship |
| `vanilla_blocks.world_recovery_seconds` | 3600 | Repair time of a damaged vanilla block in the world (0 to 604,800 s) |
| `docking.grab_break_force_kn` | 3000 | Holding force of one pad while towing, in kN |
| `connectors.eject_items_per_second` | 64 | Throw out mode rate (0 disables the mode) |
