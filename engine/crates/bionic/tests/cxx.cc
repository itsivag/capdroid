// C++ with Android's libc++: exceptions, threads, conditions, clocks, streams, files, thread_local, locales
// flags: -lc++_shared
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <filesystem>
#include <fstream>
#include <future>
#include <iomanip>
#include <iostream>
#include <locale>
#include <map>
#include <mutex>
#include <regex>
#include <shared_mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include "check.h"

static std::atomic<int> ended{0};
struct Watched {
  std::string text = "alive";
  ~Watched() { ended++; }
};
static thread_local Watched watched;

__attribute__((noinline)) static void thrower(int i) {
  if (i) throw std::out_of_range("thrown " + std::to_string(i));
}

struct AtEnd {
  ~AtEnd() { puts("static destructor ran"); }
} at_end;

extern "C" int test(void) {
  try {
    thrower(3);
    CHECK(false);
  } catch (const std::exception& e) {
    CHECK(std::string(e.what()) == "thrown 3");
  }
  std::exception_ptr carried;
  std::thread([&] {
    try {
      thrower(4);
    } catch (...) {
      carried = std::current_exception();
    }
  }).join();
  try {
    std::rethrow_exception(carried);
  } catch (const std::out_of_range& e) {
    CHECK(std::string(e.what()) == "thrown 4");
  }

  std::mutex m;
  std::condition_variable cv;
  std::shared_mutex sm;
  std::recursive_mutex rm;
  int ready = 0;
  long sum = 0;
  std::vector<std::thread> threads;
  for (int i = 0; i < 8; i++)
    threads.emplace_back([&, i] {
      watched.text += std::to_string(i);
      for (int j = 0; j < 1000; j++) {
        std::lock_guard g(m);
        std::lock_guard r(rm);
        sum++;
      }
      std::shared_lock s(sm);
      std::unique_lock l(m);
      ready++;
      cv.notify_all();
      cv.wait(l, [&] { return ready == 8; });
    });
  for (auto& t : threads) t.join();
  CHECK(sum == 8000 && ended == 8);

  auto start = std::chrono::steady_clock::now();
  {
    std::unique_lock l(m);
    CHECK(cv.wait_for(l, std::chrono::milliseconds(30)) == std::cv_status::timeout);
  }
  std::this_thread::sleep_for(std::chrono::milliseconds(20));
  auto took = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
  CHECK(took >= 45 && took < 1000);
  CHECK(std::chrono::system_clock::now().time_since_epoch() > std::chrono::hours(24 * 365 * 50));

  std::promise<int> p;
  auto f = p.get_future();
  std::thread giver([&] { p.set_value(9); });
  CHECK(f.wait_for(std::chrono::seconds(2)) == std::future_status::ready && f.get() == 9);
  giver.join();
  CHECK(std::async(std::launch::async, [] { return 5; }).get() == 5);
  static std::once_flag flag;
  int called = 0;
  for (int i = 0; i < 3; i++) std::call_once(flag, [&] { called++; });
  CHECK(called == 1);

  std::stringstream s;
  s << 42 << ' ' << std::fixed << std::setprecision(3) << 3.14159 << ' ' << std::hex << 255 << ' ' << 2.5L;
  CHECK(s.str() == "42 3.142 ff 2.500");
  int i;
  double d;
  std::istringstream in("17 2.25 word");
  std::string word;
  CHECK((in >> i >> d >> word) && i == 17 && d == 2.25 && word == "word");
  CHECK(std::to_string(1.5) == "1.500000" && std::to_wstring(12) == L"12" && std::stod("2.5") == 2.5 && std::stold("1.25") == 1.25L && std::stoi("-8") == -8);
  std::cout << "cout works " << 1 << std::endl;
  std::wcout << L"wcout works" << std::endl;
  std::cerr << "cerr works" << std::endl;
  std::locale c = std::locale("C.UTF-8");
  CHECK(std::isalpha('a', c) && std::toupper('a', std::locale::classic()) == 'A');
  CHECK(std::regex_match("abc123", std::regex("[a-c]+\\d+")));

  namespace fs = std::filesystem;
  fs::path dir = "/data/cxx";
  fs::remove_all(dir);
  CHECK(fs::create_directories(dir / "a/b"));
  std::ofstream(dir / "a/b/file") << "content\n";
  CHECK(fs::exists(dir / "a/b/file") && fs::file_size(dir / "a/b/file") == 8 && fs::is_directory(dir / "a"));
  std::ifstream read(dir / "a/b/file");
  CHECK(std::getline(read, word) && word == "content");
  fs::copy_file(dir / "a/b/file", dir / "copy");
  int files = 0;
  for (auto& e : fs::recursive_directory_iterator(dir)) files += e.is_regular_file();
  CHECK(files == 2 && fs::space(dir).available > 0);
  std::error_code none;
  CHECK(fs::file_size(dir / "none", none) == (uintmax_t)-1 && none.value() == ENOENT && none.message() == "No such file or directory");
  CHECK(fs::remove_all(dir) == 5);
  try {
    std::vector<int>().at(1);
    CHECK(false);
  } catch (const std::out_of_range&) {
  }
  return 0;
}
