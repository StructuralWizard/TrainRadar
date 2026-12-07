-- The roads a bus may take, for fitting England's bus lines to the map
-- (.github/workflows/bus-lines.yml; tools/uk/bus-lines.py --osrm). OSRM's
-- own car profile, with the three things that sent lines the wrong way
-- (route 132 round IKEA in Greenwich, 7 December 2026):
--   * buses may use what is closed to cars but open to them: busways
--     (highway=busway), bus-only roads and gates (bus=yes, psv=yes over
--     motor_vehicle=no or access=no; bus traps);
--   * car parks' aisles, driveways and drive-throughs aren't roads to snap
--     a stop to or cut through;
--   * traffic keeps left.
-- Loaded from /opt beside car.lua, so its libraries are found.
local car = dofile('/opt/car.lua')
local car_setup = car.setup

car.setup = function()
  local profile = car_setup()
  profile.properties.left_hand_driving = true
  -- A bus's own tags first, then a car's.
  profile.access_tags_hierarchy = Sequence { 'bus', 'psv', 'motorcar', 'motor_vehicle', 'vehicle', 'access' }
  -- access=psv lets a bus through.
  profile.access_tag_blacklist['psv'] = nil
  profile.access_tag_whitelist['psv'] = true
  profile.access_tag_whitelist['bus'] = true
  profile.barrier_whitelist['bus_trap'] = true
  profile.barrier_whitelist['sump_buster'] = true
  profile.speeds.highway['busway'] = 30
  profile.speeds.highway['bus_guideway'] = 30
  profile.service_tag_forbidden['parking_aisle'] = true
  profile.service_tag_forbidden['driveway'] = true
  profile.service_tag_forbidden['drive-through'] = true
  profile.service_tag_forbidden['drive-thru'] = true
  return profile
end

return car
