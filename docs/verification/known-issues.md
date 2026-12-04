<!-- Written by Claude; moved by Gemini; edited by Claude (M9 close: the season jump, ship wind shelter and the flaky game tests). -->
# Known issues

Problems we know about and have not fixed, with the workaround. Add a line when you find one; remove it when it is fixed.

## Meteodyne

- **`/meteodyne weather climatology run` on a dedicated server.** The run takes about 2 minutes on the server thread
  (it builds the weather field before it starts), and the dedicated server's watchdog (`max-tick-time` in
  `server.properties`, 60000 ms by default) kills the server. Run it in singleplayer, or set `max-tick-time=-1` first.
  Found in split step 3; the same code behaves the same before the split.
- **An instant season change makes the outside air step for a few minutes.** The weather field stores each cell's
  climate normal and refreshes a few cells a tick, so when the season jumps (the debug override; a season mod that
  skips ahead) a cell's anomaly (its air less its stored normal) steps by up to the summer-to-winter difference as the
  refresh reaches it: the outside air there moves 5-20 C in a tick or two, minutes after the jump. A ship's or room's
  air doesn't jump with it, so offsets read against the outside air move too. The calendar moving day by day is
  unaffected, and the climatology run refreshes every normal itself. Fix when needed: refresh all normals
  (`WeatherSim.refreshAllNormals`) whenever the season is overridden. Found in M9f f3 (the flight game test read
  across it; its read was fixed). Left for now (Bright, 2026-12-04).
- **A ship flying low past blocks loses its own headwind.** `SableHeatShips.shipAir` scales the whole apparent wind
  (the weather wind less the ship's velocity) by `Shelter.exposure` from world blocks within `sideReach` of the ship,
  as LEGACY did. A moored ship in a hangar is sheltered as it should be, but a ship moving past a cliff, a dock or
  through a tunnel loses the wind of its own motion too, so its open rooms read as calm. Physically only the weather's
  part is sheltered. Fix when needed: scale the weather wind by the exposure, then subtract the ship's velocity. Found
  in M9e (a test ship at ground level in the game-test arena read 0.001 m/s at cruise). Left for now (Bright,
  2026-12-04).

## Game tests

- **Flaky Empire colony game tests in the full check.** Each full check fails a few of these, a different few each
  run, on main as on branches: civilianPathfindsAroundLitBonfireWithoutEnteringOrBurning, the farmer shift tests
  (farmerHarvestsReplantsAndDumps..., farmerChoosesSeedingFirst..., farmerWalksToSeedShed..., endOfShiftStows...,
  overflowInterruption..., assignedWorkAdvancesQuota...), the chef and cookhouse tests, fisherFetchesRod...,
  roughSleeperStaysPut..., unreachableBedSkipped..., offEmpireCitizenTeleportsBack..., bedPoiReleasedOnDeath...,
  autoHomeSeedMigrates..., homeScanChecksVolume.... `loggingInDoesNotRefillEmptyGroups` fails on a null netty
  channel (a mock player with no connection). Rerun the failing server alone to confirm before chasing one. Seen
  through M9 (2026-12). Not Meteodyne's; left for now (M9 close, 2026-12-04).
