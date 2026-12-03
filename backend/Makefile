# Plain make build for machines without CMake. `make test` builds everything and runs every suite.
CXX ?= g++
CXXFLAGS ?= -std=c++17 -O2 -Wall -Wextra -Wpedantic -Wshadow -pthread
BIN = build
HEALTH_SRC = tests/health_tests.cpp tests/pd_tests.cpp tests/gov_tests.cpp tests/fit_tests.cpp

all: $(BIN)/kipimod

$(BIN)/kipimod: src/*.hpp src/main.cpp
	@mkdir -p $(BIN)
	$(CXX) $(CXXFLAGS) -o $@ src/main.cpp

$(BIN)/kipimo_tests: src/*.hpp tests/test_main.cpp
	@mkdir -p $(BIN)
	$(CXX) $(CXXFLAGS) -o $@ tests/test_main.cpp

$(BIN)/kipimo_health_tests: src/*.hpp $(HEALTH_SRC)
	@mkdir -p $(BIN)
	$(CXX) $(CXXFLAGS) -o $@ $(HEALTH_SRC)

test: $(BIN)/kipimo_tests $(BIN)/kipimo_health_tests $(BIN)/kipimod
	node tests/gen_bundle_fixtures.js
	./$(BIN)/kipimo_health_tests --emit-cfg ../shared/clinic_defaults.json
	./$(BIN)/kipimo_health_tests --emit tests/health_golden.json
	./$(BIN)/kipimo_tests
	python3 ../tools/test_pd_analyse.py
	./tests/smoke.sh $(BIN)/kipimod

clean:
	rm -rf $(BIN)

.PHONY: all test clean
