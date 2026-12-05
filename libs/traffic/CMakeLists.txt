project(traffic)

set(SRC
  mvt_reader.cpp
  mvt_reader.hpp
  speed_groups.cpp
  speed_groups.hpp
  tomtom_flow.cpp
  tomtom_flow.hpp
  traffic_cache.cpp
  traffic_cache.hpp
  traffic_info.cpp
  traffic_info.hpp
)

omim_add_library(${PROJECT_NAME} ${SRC})

target_link_libraries(${PROJECT_NAME}
  PUBLIC
    indexer
  PRIVATE
    base
    coding
    platform
    routing_common
)

omim_add_test_subdirectory(traffic_tests)
