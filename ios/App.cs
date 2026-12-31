using System;
using Foundation;
using UIKit;

namespace Shizhen.Phone;

[Register("AppDelegate")]
public sealed class AppDelegate : UIApplicationDelegate
{
    static void Main(string[] args) => UIApplication.Main(args, null, typeof(AppDelegate));
}

[Register("ShizhenScene")]
[Preserve(AllMembers = true)]
public sealed class Scene : UIWindowSceneDelegate
{
    public override UIWindow? Window { get; set; }

    public override void WillConnect(UIScene scene, UISceneSession session, UISceneConnectionOptions options)
    {
        var nav = new UINavigationController(new Home());
        nav.NavigationBar.PrefersLargeTitles = true;
        Window = new UIWindow((UIWindowScene)scene) {
            TintColor = UIColor.FromRGB(27, 159, 126), RootViewController = nav
        };
        Window.MakeKeyAndVisible();
    }
}
