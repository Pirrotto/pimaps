project(traffic_tests)

set(SRC
  pimaps_tomtom_tests.cpp
  traffic_info_test.cpp
)

omim_add_test(${PROJECT_NAME} ${SRC} REQUIRE_QT)

target_link_libraries(${PROJECT_NAME}
  PRIVATE
    indexer
    platform
    platform_tests_support
    traffic
)
