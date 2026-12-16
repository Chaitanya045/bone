// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

#ifndef BONE_ANDROID_SWITCHER_BONE_SWITCHER_SCENE_LAYER_H_
#define BONE_ANDROID_SWITCHER_BONE_SWITCHER_SCENE_LAYER_H_

#include <jni.h>

#include "base/containers/flat_map.h"
#include "base/memory/raw_ptr.h"
#include "base/memory/scoped_refptr.h"
#include "chrome/browser/ui/android/layouts/scene_layer.h"
#include "third_party/skia/include/core/SkColor.h"

namespace cc::slim {
class Layer;
class SolidColorLayer;
}  // namespace cc::slim

namespace android {
class ContentLayer;
class TabContentManager;
}  // namespace android

namespace bone {

// Bone's card switcher (BoneSwitcherSceneLayer.java): tabs as rounded, scaled
// cards over a solid background. A card is a clipping layer holding a fill
// (shown where the tab has no thumbnail yet) and the tab's content: the live
// layer for the current tab, the cached thumbnail for the others.
class BoneSwitcherSceneLayer : public android::SceneLayer {
 public:
  BoneSwitcherSceneLayer(JNIEnv* env,
                         const base::android::JavaRef<jobject>& jobj);
  BoneSwitcherSceneLayer(const BoneSwitcherSceneLayer&) = delete;
  BoneSwitcherSceneLayer& operator=(const BoneSwitcherSceneLayer&) = delete;
  ~BoneSwitcherSceneLayer() override;

  void SetTabContentManager(
      JNIEnv* env,
      const base::android::JavaRef<jobject>& jtab_content_manager);
  void BeginFrame(JNIEnv* env, int32_t background_color);
  void PutCard(JNIEnv* env,
               int32_t tab_id,
               bool can_use_live_layer,
               bool has_content,
               int32_t card_color,
               float x,
               float y,
               float width,
               float height,
               float scale_x,
               float scale_y,
               float radius,
               float alpha,
               float dim_alpha);
  void EndFrame(JNIEnv* env);

  bool ShouldShowBackground() override;
  SkColor GetBackgroundColor() override;

 private:
  struct Card {
    Card();
    Card(Card&&);
    Card& operator=(Card&&);
    ~Card();

    scoped_refptr<cc::slim::Layer> clip;
    scoped_refptr<cc::slim::SolidColorLayer> fill;
    scoped_refptr<android::ContentLayer> content;
    scoped_refptr<cc::slim::SolidColorLayer> dim;
    bool used = false;
  };

  base::flat_map<int32_t, Card> cards_;
  raw_ptr<android::TabContentManager> tab_content_manager_ = nullptr;
  SkColor background_color_ = SK_ColorBLACK;
};

}  // namespace bone

#endif  // BONE_ANDROID_SWITCHER_BONE_SWITCHER_SCENE_LAYER_H_
