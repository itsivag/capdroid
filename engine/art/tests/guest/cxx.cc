#include <jni.h>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

static void deeper(int n) {
  if (n == 0) throw std::runtime_error("bottom");
  deeper(n - 1);
}

extern "C" JNIEXPORT jstring JNICALL Java_Main_cxx(JNIEnv* env, jclass, jint depth) {
  std::string said;
  try {
    deeper(depth);
  } catch (const std::exception& e) {
    said = std::string("caught ") + e.what() + " at " + std::to_string(depth);
  }
  std::mutex m;
  std::vector<std::thread> threads;
  int ran = 0;
  for (int i = 0; i < 8; i++) threads.emplace_back([&] { std::lock_guard<std::mutex> g(m); ran++; });
  for (auto& t : threads) t.join();
  // the C++ forms of the calls hand on a va_list
  jclass math = env->FindClass("java/lang/Math");
  if (env->CallStaticIntMethod(math, env->GetStaticMethodID(math, "max", "(II)I"), ran, 3) != ran) said = "wrong";
  return env->NewStringUTF((said + ", threads " + std::to_string(ran)).c_str());
}
